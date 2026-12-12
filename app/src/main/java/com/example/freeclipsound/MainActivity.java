package com.example.freeclipsound;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.provider.OpenableColumns;
import android.database.Cursor;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.util.Base64;
import android.view.*;
import android.webkit.*;
import android.widget.FrameLayout;
import org.json.*;
import java.io.*;
import java.util.*;

public class MainActivity extends Activity {
    private static final String ORIGIN = "https://studio.invalid/";
    private static final int IMPORT = 1, EXPORT = 2, PERMISSIONS = 3, BACKUP = 5, RESTORE_LIBRARY = 6;
    private boolean archiveBusy, webReady;
    private String currentTab = "edit";
    private File pendingArchive;
    private String archiveCallback;
    private WebView web;
    private FrameLayout root;
    private DiagnosticLog diagnosticLog;
    private ValueCallback<Uri[]> fileChoice;
    private byte[] pendingExport;
    private volatile File importedMp3;
    private Thread videoImport;
    private boolean videoImportCancelled;
    private BluetoothLeScanner scanner;
    private ScanCallback currentScan;
    private final Map<String,Found> found = new LinkedHashMap<>();
    private long lastScanPublish;
    private String pairingAddress = "";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable pairTimeout = () -> {
        if (!pairingAddress.isEmpty()) { pairingAddress = ""; publish("配对未完成，请重试"); }
    };
    private final Runnable finishScan = () -> {stopScan(); publish("扫描结束");};
    private boolean scanAfterGrant;
    private static final int TONE_PERMISSIONS = 4;
    private static final String DEVICE_PREFS = "device_target";
    private volatile boolean toneBusy;
    private String pendingToneEncoded;
    private boolean pendingRestore;
    private volatile boolean caseVolumeBusy;
    private boolean pendingCaseVolumeRequest;
    private Integer pendingCaseVolume;

    private static final class Found {
        final String name;
        final int rssi;
        Found(String name, int rssi) { this.name = name; this.rssi = rssi; }
    }

    /** 配对结果由系统广播回传，成功后直接设为盒音目标。 */
    private final BroadcastReceiver bondReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null || !BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(intent.getAction())) return;
            BluetoothDevice device;
            try { device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE); }
            catch (RuntimeException ignored) { return; }
            if (device == null) return;
            String address;
            String name;
            try { address = device.getAddress(); name = device.getName(); }
            catch (SecurityException ignored) { return; }
            if (pairingAddress.isEmpty() || !pairingAddress.equals(address)) return;
            int state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR);
            if (state == BluetoothDevice.BOND_BONDED) {
                pairingAddress = "";
                handler.removeCallbacks(pairTimeout);
                if (name == null || name.trim().isEmpty()) name = "已配对耳机";
                diagnosticLog.record("pair bonded");
                found.remove(address);
                saveTarget(address, name);
                publish("已配对「" + name + "」，并设为盒音目标");
            } else if (state == BluetoothDevice.BOND_NONE) {
                pairingAddress = "";
                handler.removeCallbacks(pairTimeout);
                diagnosticLog.record("pair failed");
                publish("配对失败，请重试");
            } else if (state == BluetoothDevice.BOND_BONDING) {
                publish("正在配对，请在系统提示中确认");
            }
        }
    };

    @android.annotation.TargetApi(30)
    private void layoutWebViewWithinInsets(WindowInsets insets) {
        Insets safeArea = Insets.max(
                insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()),
                insets.getInsets(WindowInsets.Type.ime()));
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) web.getLayoutParams();
        if (params.leftMargin == safeArea.left && params.topMargin == safeArea.top
                && params.rightMargin == safeArea.right && params.bottomMargin == safeArea.bottom) return;
        params.setMargins(safeArea.left, safeArea.top, safeArea.right, safeArea.bottom);
        web.setLayoutParams(params);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        diagnosticLog = DiagnosticLog.get(this);
        try {
            IntentFilter bondFilter = new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(bondReceiver, bondFilter, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(bondReceiver, bondFilter);
        } catch (Exception e) { diagnosticLog.record("bond receiver unavailable"); }
        web = new WebView(this);
        root = new FrameLayout(this);
        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        root.setBackgroundColor(night ? 0xff121a17 : 0xfff5f4ee);
        if (Build.VERSION.SDK_INT >= 35) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                layoutWebViewWithinInsets(insets);
                // The WebView's bounds already exclude the unsafe area.
                return WindowInsets.CONSUMED;
            });
        }
        // Older Android versions already fit the content to the system bars.
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 35) {
            // Reserve the system bars before the first frame, then track live changes.
            layoutWebViewWithinInsets(getWindowManager().getCurrentWindowMetrics().getWindowInsets());
            root.post(root::requestApplyInsets);
        }
        if (state != null && state.getString("archiveFile") != null) {
            String name = state.getString("archiveFile");
            if (name.matches("audio-backup-[0-9]+\\.zip")) {
                pendingArchive = new File(getCacheDir(), name);
                archiveBusy = pendingArchive.isFile();
            }
        }
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        if (Build.VERSION.SDK_INT >= 33) s.setAlgorithmicDarkeningAllowed(false);
        web.setWebViewClient(new WebViewClient(){
            @Override public void onPageFinished(WebView view, String url) {
                webReady = true;
                if (archiveCallback != null) {
                    web.evaluateJavascript(archiveCallback, null);
                    archiveCallback = null;
                }
            }
            @Override public boolean shouldOverrideUrlLoading(WebView w, WebResourceRequest request){return true;}
            @Override public WebResourceResponse shouldInterceptRequest(WebView w, WebResourceRequest req){
                String url = req.getUrl().toString();
                if (url.startsWith(ORIGIN)) {
                    String name = url.substring(ORIGIN.length());
                    try {
                        if (name.matches("video-audio-[0-9]+\\.mp3")) {
                            File file = importedMp3;
                            if (file != null && name.equals(file.getName())) {
                                return new WebResourceResponse("audio/mpeg", null, new FileInputStream(file));
                            }
                            return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                                    Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
                        }
                        if (name.matches("(index\\.html|ui\\.css|studio\\.js)")) {
                            String mime = name.endsWith("js") ? "application/javascript" : name.endsWith("css") ? "text/css" : "text/html";
                            return new WebResourceResponse(mime,"UTF-8",getAssets().open(name));
                        }
                        if (name.matches("tone_(clear|gentle|drop|morning)\\.wav")) {
                            int id;
                            switch (name) {
                                case "tone_clear.wav": id = R.raw.tone_clear; break;
                                case "tone_gentle.wav": id = R.raw.tone_gentle; break;
                                case "tone_drop.wav": id = R.raw.tone_drop; break;
                                default: id = R.raw.tone_morning;
                            }
                            return new WebResourceResponse("audio/wav",null,getResources().openRawResource(id));
                        }
                    } catch(Exception ignored) { }
                }
                return new WebResourceResponse("text/plain","utf-8",new ByteArrayInputStream(new byte[0]));
            }
        });
        web.setWebChromeClient(new WebChromeClient(){
            @Override public boolean onShowFileChooser(WebView w, ValueCallback<Uri[]> cb, FileChooserParams p){
                if (videoImport != null) { cb.onReceiveValue(null); return true; }
                if (fileChoice!=null) fileChoice.onReceiveValue(null);
                fileChoice=cb;
                Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"audio/*","video/*"});
                try {startActivityForResult(pick,IMPORT);} catch(ActivityNotFoundException e){fileChoice=null;cb.onReceiveValue(null);notifyUser("未找到系统文件选择器");}
                return true;
            }
        });
        web.addJavascriptInterface(new Phone(),"Phone");
        web.loadUrl(ORIGIN+"index.html");
    }
    private void notifyUser(String text){if(isDestroyed())return;web.evaluateJavascript("notice("+JSONObject.quote(text)+")",null);}
    public final class Phone {
        @JavascriptInterface public void backupAudio(String library) {
            runOnUiThread(() -> startAudioBackup(library, false));
        }
        @JavascriptInterface public void shareAudioBackup(String library) {
            runOnUiThread(() -> startAudioBackup(library, true));
        }
        @JavascriptInterface public void restoreAudio() { runOnUiThread(() -> {
            if (archiveBusy) return;
            archiveBusy = true;
            try {
                Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES,
                                new String[]{"application/zip", "application/x-zip-compressed", "application/octet-stream"});
                startActivityForResult(pick, RESTORE_LIBRARY);
            } catch (Exception e) { finishArchive("无法打开备份选择器，请重试"); }
        }); }
        @JavascriptInterface public String getDiagnosticLog() { return diagnosticLog.report(); }
        @JavascriptInterface public void shareDiagnosticLog() { runOnUiThread(() -> {
            String report = diagnosticLog.report();
            if (report.isEmpty()) { notifyUser("还没有诊断日志"); return; }
            Intent share = new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "盒音工坊蓝牙诊断日志")
                    .putExtra(Intent.EXTRA_TEXT, report);
            try { startActivity(Intent.createChooser(share, "分享诊断日志")); }
            catch (ActivityNotFoundException e) { notifyUser("没有可用的分享应用"); }
        }); }
        @JavascriptInterface public void clearDiagnosticLog() { runOnUiThread(() -> {
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle("清空诊断日志？")
                    .setMessage("将删除此手机上已保存的诊断记录。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("清空", (dialog, button) -> {
                        diagnosticLog.clear();
                        web.evaluateJavascript("window.refreshDiagnosticLog && refreshDiagnosticLog()", null);
                    }).show();
        }); }
        @JavascriptInterface public void openProject(boolean original) { runOnUiThread(() -> {
            String url = original ? "https://github.com/Kurasen/BoxTone" : "https://github.com/shoufffeng-bit/BoxTone-Android";
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)); }
            catch (ActivityNotFoundException e) { notifyUser("请安装浏览器后打开仓库地址"); }
        }); }

        @JavascriptInterface public void tab(String id){runOnUiThread(()->{currentTab=id==null||id.isEmpty()?"edit":id;});}
        @JavascriptInterface public void theme(boolean dark){runOnUiThread(()->{
            int bg=dark?0xff121a17:0xfff5f4ee;
            root.setBackgroundColor(bg);web.setBackgroundColor(bg);
            if (Build.VERSION.SDK_INT < 35) {
                getWindow().setNavigationBarColor(bg);getWindow().setStatusBarColor(bg);
            }
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController controller=getWindow().getInsetsController();
                if(controller!=null){
                    int mask=WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS|WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    controller.setSystemBarsAppearance(dark?0:mask,mask);
                }
            } else {
                int flags=dark?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                getWindow().getDecorView().setSystemUiVisibility(flags);
            }
        });}
        @JavascriptInterface public void devices(boolean scan){runOnUiThread(()->devicesAction(scan));}
        @JavascriptInterface public void deviceSummary(){runOnUiThread(()->publish(""));}
        @JavascriptInterface public void selectDevice(String address){runOnUiThread(()->selectDeviceAction(address));}
        @JavascriptInterface public void pairDevice(String address){runOnUiThread(()->pairDeviceAction(address));}
        @JavascriptInterface public void settings(){runOnUiThread(()->startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));}
        @JavascriptInterface public void writeTone(String encoded){runOnUiThread(() -> startToneWrite(encoded, false));}
        @JavascriptInterface public void restoreDefault(){runOnUiThread(() -> startToneWrite(null, true));}
        @JavascriptInterface public void readCaseVolume(){runOnUiThread(() -> startCaseVolume(null));}
        @JavascriptInterface public void setCaseVolume(int volume){runOnUiThread(() -> startCaseVolume(volume));}
        @JavascriptInterface public void cancelVideoImport() { runOnUiThread(() -> {
            if (videoImport != null) {
                videoImportCancelled = true;
                videoImport.interrupt();
            }
        }); }
        @JavascriptInterface public void releaseVideoAudio(String name) { runOnUiThread(() -> {
            File file = importedMp3;
            if (file != null && file.getName().equals(name)) {
                importedMp3 = null;
                file.delete();
            }
        }); }
        @JavascriptInterface public void exportRaw(String title,String encoded){runOnUiThread(()->{
            if(pendingExport!=null || encoded.length()>124696)return;
            try {
                byte[] bytes=Base64.decode(encoded,Base64.DEFAULT);
                if(bytes.length==0||bytes.length%2!=0||bytes.length>93520)throw new IllegalArgumentException();
                pendingExport=bytes;
                startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/wav").putExtra(Intent.EXTRA_TITLE,title.replaceAll("[^\\p{L}\\p{N}_-]","_")+".wav"),EXPORT);
            }catch(Exception e){pendingExport=null;notifyUser("无法创建导出文件");}
        });}
    }
    private void archiveScript(String script) {
        if (isDestroyed()) return;
        if (webReady) web.evaluateJavascript(script, null);
        else archiveCallback = script;
    }

    private void finishArchive(String message) {
        archiveBusy = false;
        archiveScript("window.finishArchive && finishArchive(" + JSONObject.quote(message) + ")");
    }

    private void startAudioBackup(String library, boolean share) {
        if (archiveBusy) return;
        archiveBusy = true;
        new Thread(() -> {
            File archive = null;
            try {
                archive = share ? AudioShareCache.create(getCacheDir())
                        : new File(getCacheDir(), "audio-backup-" + System.nanoTime() + ".zip");
                try (OutputStream output = new FileOutputStream(archive)) {
                    AudioArchive.write(output, library);
                }
                File readyArchive = archive;
                runOnUiThread(() -> openAudioBackup(readyArchive, share));
            } catch (Exception e) {
                if (archive != null) archive.delete();
                runOnUiThread(() -> finishArchive("打包失败，请检查音效数据和可用空间"));
            }
        }, "audio-library-backup").start();
    }

    private void openAudioBackup(File archive, boolean share) {
        if (isFinishing() || isDestroyed()) { archive.delete(); return; }
        try {
            String date = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
            String name = "盒音工坊-音频备份-" + date + ".zip";
            if (share) {
                Uri uri = AudioBackupProvider.getUriForFile(this, getPackageName() + ".audio-share", archive, name);
                Intent send = new Intent(Intent.ACTION_SEND).setType("application/zip")
                        .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                send.setClipData(ClipData.newRawUri(name, uri));
                startActivity(Intent.createChooser(send, "分享音频备份"));
                // The receiving app may read the ZIP after our activity resumes.
                finishArchive("未显示 QQ 或微信？可先保存 ZIP，再在聊天中作为文件发送。");
            } else {
                pendingArchive = archive;
                Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/zip").putExtra(Intent.EXTRA_TITLE, name);
                startActivityForResult(save, BACKUP);
            }
        } catch (Exception e) {
            archive.delete();
            pendingArchive = null;
            finishArchive(share ? "无法打开分享面板，请先保存 ZIP 后再发送" : "无法选择备份保存位置，请重试");
        }
    }

    private void saveAudioBackup(Uri uri) {
        File archive = pendingArchive;
        pendingArchive = null;
        if (uri == null || archive == null) {
            if (archive != null) archive.delete();
            finishArchive(uri == null ? "已取消音频打包" : "备份已失效，请重新打包");
            return;
        }
        new Thread(() -> {
            String message = "音频备份 ZIP 已保存";
            try (InputStream input = new FileInputStream(archive);
                    OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
                if (output == null) throw new IOException("无法写入文件");
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            } catch (Exception e) {
                message = "备份保存失败，请检查可用空间并重新打包";
                try { android.provider.DocumentsContract.deleteDocument(getContentResolver(), uri); }
                catch (Exception ignored) { }
            } finally { archive.delete(); }
            String result = message;
            runOnUiThread(() -> finishArchive(result));
        }, "audio-library-export").start();
    }

    private void restoreAudioBackup(Uri uri) {
        if (uri == null) { finishArchive("已取消音频恢复"); return; }
        archiveBusy = true;
        new Thread(() -> {
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException("无法读取备份");
                String library = AudioArchive.read(input);
                runOnUiThread(() -> {
                    archiveBusy = false;
                    archiveScript("window.restoreAudioLibrary && restoreAudioLibrary(" + library + ")");
                });
            } catch (Exception e) {
                runOnUiThread(() -> finishArchive("恢复失败，备份可能损坏、格式不支持或超过大小限制"));
            }
        }, "audio-library-restore").start();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (pendingArchive != null) state.putString("archiveFile", pendingArchive.getName());
    }

    private void stopScanForTone() {
        if (currentScan != null) {
            stopScan();
            publish("扫描已停止");
        }
    }

    private boolean hasTonePermissions() {
        return Build.VERSION.SDK_INT < 31 || (granted(Manifest.permission.BLUETOOTH_CONNECT)
                && granted(Manifest.permission.BLUETOOTH_SCAN));
    }

    private void startToneWrite(String encoded, boolean restore) {
        if (!pairingAddress.isEmpty()) { updateTone(0, "请等配对完成后再操作", false); return; }
        if (toneBusy) return;
        if (caseVolumeBusy || pendingCaseVolumeRequest) {
            updateTone(0, "请等音量操作结束后再写入", false);
            return;
        }
        if (!hasTonePermissions()) {
            diagnosticLog.record("write permission requested");
            pendingToneEncoded = encoded;
            pendingRestore = restore;
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN}, TONE_PERMISSIONS);
            return;
        }
        final byte[] pcm;
        if (!restore) {
            try {
                pcm = Base64.decode(encoded == null ? "" : encoded, Base64.DEFAULT);
                if (pcm.length == 0 || pcm.length % 2 != 0 || pcm.length > HuaweiBoxTone.MAX_PCM) throw new IllegalArgumentException();
            } catch (Exception e) { updateTone(0, "音效数据无效，请重新生成选段", false); return; }
        } else { pcm = null; }
        stopScanForTone();
        toneBusy = true;
        updateTone(0, restore ? "准备恢复默认盒音" : "准备写入充电盒", true);
        DiagnosticLog.Operation trace = diagnosticLog.start(restore ? "tone_restore" : "tone_write");
        new Thread(() -> {
            int result = 0;
            String message;
            try {
                HuaweiBoxTone.Progress callback = (progress, detail) -> updateTone(progress, detail, true);
                String outcome = null;
                if (restore) HuaweiBoxTone.restore(selectedDevice(), callback, trace);
                else outcome = HuaweiBoxTone.write(pcm, selectedDevice(), callback, trace);
                trace.event("complete");
                result = 100;
                message = restore ? "已恢复默认开盖音" : outcome == null ? "传输已结束，请合盖后重新打开试听" : outcome;
            } catch (Exception e) {
                trace.failure("failed", e);
                message = e.getMessage() == null ? "操作失败，请检查蓝牙连接" : e.getMessage();
            }
            int percent = result;
            String status = message;
            runOnUiThread(() -> {
                toneBusy = false;
                updateTone(percent, status, false);
            });
        }, "box-tone-write").start();
    }

    private void publishCaseVolume(Integer volume, String message, boolean busy) {
        String value = volume == null ? "null" : Integer.toString(volume);
        runOnUiThread(() -> {
            if (isDestroyed()) return;
            web.evaluateJavascript("window.updateCaseVolume && updateCaseVolume(" + value + ","
                    + JSONObject.quote(message == null ? "" : message) + "," + busy + ")", null);
        });
    }

    private void startCaseVolume(Integer volume) {
        if (!pairingAddress.isEmpty()) { publishCaseVolume(null, "请等配对完成后再操作", false); return; }
        if (caseVolumeBusy || pendingCaseVolumeRequest) return;
        if (toneBusy) {
            publishCaseVolume(null, "请等当前操作结束后再调整音量", false);
            return;
        }
        if (volume != null && (volume < 0 || volume > 15)) {
            publishCaseVolume(null, "音量范围为 0–15", false);
            return;
        }
        if (!hasTonePermissions()) {
            diagnosticLog.record("volume permission requested");
            pendingCaseVolumeRequest = true;
            pendingCaseVolume = volume;
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN}, TONE_PERMISSIONS);
            return;
        }
        stopScanForTone();
        caseVolumeBusy = true;
        publishCaseVolume(null, "正在查找已配对的耳机…", true);
        DiagnosticLog.Operation trace = diagnosticLog.start(volume == null ? "volume_read" : "volume_set");
        new Thread(() -> {
            Integer actual = null;
            String message;
            try {
                actual = HuaweiBoxTone.caseVolume(volume, selectedDevice(), detail -> publishCaseVolume(null, detail, true), trace);
                trace.event("complete");
                message = volume == null ? "已读取充电盒音量" : "充电盒已返回新音量，请合盖后重新打开试听";
            } catch (Exception e) {
                trace.failure("failed", e);
                message = e.getMessage() == null ? "音量操作失败，请确认盒盖已打开" : e.getMessage();
            }
            Integer result = actual;
            String status = message;
            runOnUiThread(() -> {
                caseVolumeBusy = false;
                publishCaseVolume(result, status, false);
            });
        }, "box-tone-volume").start();
    }

    private void updateTone(int percent, String message, boolean busy) {
        runOnUiThread(() -> {
            if (isDestroyed()) return;
            web.evaluateJavascript("window.updateTone && updateTone(" + percent + "," + JSONObject.quote(message) + "," + busy + ")", null);
        });
    }
    @Override protected void onActivityResult(int req,int result,Intent data){
        super.onActivityResult(req,result,data);
        Uri uri=result==RESULT_OK&&data!=null?data.getData():null;
        if (req == BACKUP) { saveAudioBackup(uri); return; }
        if (req == RESTORE_LIBRARY) { restoreAudioBackup(uri); return; }
        if (req == IMPORT && fileChoice != null) {
            ValueCallback<Uri[]> callback = fileChoice;
            fileChoice = null;
            if (uri == null) {
                callback.onReceiveValue(null);
                return;
            }
            try {
                String mime = getContentResolver().getType(uri);
                if (mime != null && mime.startsWith("video/")) {
                    callback.onReceiveValue(null);
                    startVideoImport(uri, null);
                } else if (mime != null && mime.startsWith("audio/")) {
                    callback.onReceiveValue(new Uri[]{uri});
                } else {
                    String name = displayName(uri);
                    if (name.toLowerCase(Locale.ROOT).matches(".*\\.(mp4|m4v|mov|3gp|3gpp|mkv|webm|avi|ts|mpeg|mpg|flv|wmv)")) {
                        callback.onReceiveValue(null);
                        startVideoImport(uri, name);
                    } else {
                        callback.onReceiveValue(new Uri[]{uri});
                    }
                }
            } catch (RuntimeException e) {
                callback.onReceiveValue(null);
                notifyUser("无法读取所选文件，请重新选择");
            }
        }
        if(req==EXPORT&&pendingExport!=null){
            if(uri!=null){try(OutputStream out=getContentResolver().openOutputStream(uri,"wt")){out.write(AudioArchive.wave(pendingExport));notifyUser("已导出 WAV 文件");}catch(Exception e){notifyUser("导出失败，请重新选择保存位置");}}
            pendingExport=null;
        }
    }
    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0);
        } catch (RuntimeException ignored) { }
        String name = uri.getLastPathSegment();
        return name == null ? "视频音轨" : name;
    }

    private void updateVideoImport(int percent, String message, boolean busy) {
        if (isDestroyed()) return;
        web.evaluateJavascript("window.updateImport && updateImport(" + percent + ","
                + JSONObject.quote(message) + "," + busy + ")", null);
    }

    private void startVideoImport(Uri uri, String knownName) {
        videoImportCancelled = false;
        updateVideoImport(-1, "正在读取视频音轨…", true);
        videoImport = new Thread(() -> {
            Thread job = Thread.currentThread();
            File file = null;
            String title = null;
            String failure = null;
            try {
                file = File.createTempFile("video-audio-", ".mp3", getCacheDir());
                String original = knownName == null ? displayName(uri) : knownName;
                title = original.replaceFirst("\\.[^./]+$", "").trim();
                if (title.isEmpty()) title = "视频音轨";
                VideoAudio.extract(this, uri, file, percent -> runOnUiThread(() -> {
                    if (videoImport == job && !videoImportCancelled) {
                        updateVideoImport(percent, "正在提取音频并转换成 MP3…", true);
                    }
                }));
            } catch (VideoAudio.ImportException e) {
                failure = e.getMessage();
            } catch (IOException | RuntimeException e) {
                failure = "无法提取这段视频的音频，请换一个视频试试";
                if (!job.isInterrupted()) android.util.Log.w("VideoAudio", "Video audio import failed", e);
            }
            File result = file;
            String finalTitle = title;
            String error = failure;
            runOnUiThread(() -> {
                if (videoImport != job) {
                    if (result != null) result.delete();
                    return;
                }
                videoImport = null;
                if (videoImportCancelled || error != null) {
                    if (result != null) result.delete();
                    updateVideoImport(0, videoImportCancelled ? "已取消视频导入" : error, false);
                    return;
                }
                File old = importedMp3;
                importedMp3 = result;
                if (old != null) old.delete();
                web.evaluateJavascript("window.loadImportedAudio && loadImportedAudio("
                        + JSONObject.quote(finalTitle) + "," + JSONObject.quote(result.getName()) + ")", null);
            });
        }, "video-audio-import");
        videoImport.start();
    }

    private BluetoothManager manager(){return (BluetoothManager)getSystemService(BLUETOOTH_SERVICE);}
    private boolean granted(String p){return checkSelfPermission(p)==PackageManager.PERMISSION_GRANTED;}
    private String selectedDevice(){
        return getSharedPreferences(DEVICE_PREFS, MODE_PRIVATE).getString("address", "");
    }
    private String selectedDeviceName(){
        return getSharedPreferences(DEVICE_PREFS, MODE_PRIVATE).getString("name", "");
    }
    private boolean canReadDevices(){return Build.VERSION.SDK_INT < 31 || granted(Manifest.permission.BLUETOOTH_CONNECT);}
    private void saveTarget(String address, String name) {
        getSharedPreferences(DEVICE_PREFS, MODE_PRIVATE).edit()
                .putString("address", address).putString("name", name).apply();
        diagnosticLog.record("target selected family=" + HuaweiBoxTone.familyOf(name));
    }
    /** 保存用户在设备页点选的盒音目标；空地址表示恢复自动匹配。 */
    private boolean deviceBusy() {
        return toneBusy || caseVolumeBusy || pendingCaseVolumeRequest || pendingRestore || pendingToneEncoded != null;
    }

    private void selectDeviceAction(String address){
        if(deviceBusy()){publish("请等当前操作结束后再切换目标");return;}
        String target=(address==null?"":address).trim();
        if(!pairingAddress.isEmpty()){pairingAddress="";handler.removeCallbacks(pairTimeout);}
        if(target.isEmpty()){
            getSharedPreferences(DEVICE_PREFS, MODE_PRIVATE).edit().remove("address").remove("name").apply();
            diagnosticLog.record("target auto");
            publish("已改为自动选择耳机");
            return;
        }
        if(!canReadDevices()){publish("需要「附近设备」权限才能选择耳机");return;}
        try{
            BluetoothManager m=manager();BluetoothAdapter adapter=m==null?null:m.getAdapter();
            if(adapter==null||!adapter.isEnabled()){publish("请先开启手机蓝牙");return;}
            for(BluetoothDevice device:adapter.getBondedDevices()){
                if(!target.equals(device.getAddress()))continue;
                String name=device.getName();
                name=name==null||name.trim().isEmpty()?"未命名设备":name;
                saveTarget(target,name);
                publish("已将「"+name+"」设为盒音目标");
                return;
            }
            publish("该设备不在配对列表中，请先在系统蓝牙中配对");
        }catch(SecurityException e){publish("蓝牙权限已撤销，请重新授权");}
        catch(Exception e){publish("暂时无法读取配对设备，请稍后重试");}
    }
    /** 对扫描到的未配对设备发起系统配对，成功后由 bondReceiver 自动选中。 */
    private void pairDeviceAction(String address){
        if(deviceBusy() || !pairingAddress.isEmpty()){publish("请等当前操作结束后再配对");return;}
        String target=(address==null?"":address).trim();
        if(!target.matches("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}")){publish("设备地址无效，请重新扫描");return;}
        if(Build.VERSION.SDK_INT>=31&&!granted(Manifest.permission.BLUETOOTH_CONNECT)){publish("需要「附近设备」权限才能配对");return;}
        try{
            BluetoothManager m=manager();BluetoothAdapter adapter=m==null?null:m.getAdapter();
            if(adapter==null||!adapter.isEnabled()){publish("请先开启手机蓝牙");return;}
            BluetoothDevice device=adapter.getRemoteDevice(target);
            if(device.getBondState()==BluetoothDevice.BOND_BONDED){selectDeviceAction(target);return;}
            stopScan();
            pairingAddress=target;
            handler.removeCallbacks(pairTimeout);
            handler.postDelayed(pairTimeout,90000);
            String name=device.getName();
            if(name==null||name.trim().isEmpty())name="新设备";
            diagnosticLog.record("pair requested");
            publish("正在与「"+name+"」配对，请在系统提示中确认");
            if(!device.createBond()){pairingAddress="";handler.removeCallbacks(pairTimeout);publish("无法发起配对，请确认设备在附近后重试");}
        }catch(SecurityException e){pairingAddress="";handler.removeCallbacks(pairTimeout);publish("蓝牙权限已撤销，请重新授权");}
        catch(Exception e){pairingAddress="";handler.removeCallbacks(pairTimeout);publish("无法发起配对，请重试");}
    }
    private void devicesAction(boolean scan){
        if(scan && deviceBusy()){publish("请等当前操作结束后再扫描");return;}
        if(scan && currentScan!=null){stopScan();publish("扫描已停止");return;}
        String[] permissions=Build.VERSION.SDK_INT>=31?(scan?new String[]{Manifest.permission.BLUETOOTH_CONNECT,Manifest.permission.BLUETOOTH_SCAN}:new String[]{Manifest.permission.BLUETOOTH_CONNECT}):(scan?new String[]{Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION}:new String[]{});
        for(String p:permissions)if(!granted(p)){scanAfterGrant=scan;requestPermissions(permissions,PERMISSIONS);return;}
        if(!scan){publish("设备状态已刷新");return;}
        try{
            BluetoothAdapter adapter=manager().getAdapter();
            if(adapter==null||!adapter.isEnabled()){publish("请先开启手机蓝牙");return;}
            scanner=adapter.getBluetoothLeScanner();if(scanner==null){publish("手机暂时无法扫描");return;}
            found.clear();lastScanPublish=0;currentScan=new ScanCallback(){
                @Override public void onScanResult(int type,ScanResult r){if(this!=currentScan)return;try{
                    String n=r.getScanRecord()==null?null:r.getScanRecord().getDeviceName();
                    if(n==null)n=r.getDevice().getName();
                    if(n==null)return;
                    String address=r.getDevice().getAddress();
                    if(!found.containsKey(address) && found.size()>=50)return;
                    found.put(address,new Found(n,r.getRssi()));
                    long now=SystemClock.elapsedRealtime();
                    if(now-lastScanPublish>=400){lastScanPublish=now;publish("扫描中…");}
                }catch(SecurityException ignored){}}
                @Override public void onScanFailed(int error){if(this==currentScan){stopScan();publish("扫描失败，请检查蓝牙或稍后重试");}}
            };
            ScanSettings settings=new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
            scanner.startScan(Collections.emptyList(),settings,currentScan);handler.postDelayed(finishScan,12000);publish("扫描中…");
        }catch(SecurityException e){stopScan();publish("蓝牙权限已撤销，请重新授权");}
        catch(Exception e){stopScan();publish("无法扫描，请检查系统蓝牙设置");}
    }
    private void publish(String msg){
        JSONObject info=new JSONObject();JSONArray paired=new JSONArray();JSONArray nearby=new JSONArray();
        try{
            BluetoothManager m=manager();BluetoothAdapter a=m==null?null:m.getAdapter();
            if(a!=null && canReadDevices() && a.isEnabled()){
                Set<String> connected=new HashSet<>();
                try{for(BluetoothDevice d:m.getConnectedDevices(BluetoothProfile.A2DP))connected.add(d.getAddress());}
                catch(Exception ignored){}
                for(BluetoothDevice d:a.getBondedDevices()){
                    String name=d.getName();
                    name=name==null||name.trim().isEmpty()?"未命名设备":name;
                    JSONObject item=new JSONObject();
                    item.put("address",d.getAddress());item.put("name",name);
                    item.put("connected",connected.contains(d.getAddress()));
                    item.put("model",HuaweiBoxTone.modelLabel(name));
                    item.put("supported",HuaweiBoxTone.looksSupported(name));
                    paired.put(item);
                }
                info.put("audio",a.getProfileConnectionState(BluetoothProfile.A2DP)==BluetoothAdapter.STATE_CONNECTED?"已连接蓝牙音频":"未连接蓝牙音频");
            }
        }catch(SecurityException ignored){}catch(Exception ignored){}
        for(Map.Entry<String,Found> entry:found.entrySet()){
            try{
                Found device=entry.getValue();
                JSONObject item=new JSONObject();
                item.put("address",entry.getKey());item.put("name",device.name);item.put("rssi",device.rssi);
                item.put("model",HuaweiBoxTone.modelLabel(device.name));
                item.put("supported",HuaweiBoxTone.looksSupported(device.name));
                nearby.put(item);
            }catch(JSONException ignored){}
        }
        try{info.put("paired",paired);info.put("found",nearby);info.put("selected",selectedDevice());info.put("selectedName",selectedDeviceName());info.put("pairing",pairingAddress);info.put("status",msg);info.put("scanning",currentScan!=null);}catch(JSONException ignored){}
        if (isDestroyed()) return;
        web.evaluateJavascript("window.updateDevices && updateDevices("+info+")",null);
    }
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] g){
        super.onRequestPermissionsResult(r,p,g);
        if(r==TONE_PERMISSIONS){
            boolean ok=hasTonePermissions();
            diagnosticLog.record(ok ? "bluetooth permission granted" : "bluetooth permission denied");
            if(pendingCaseVolumeRequest){
                Integer volume=pendingCaseVolume;pendingCaseVolume=null;pendingCaseVolumeRequest=false;
                if(ok)startCaseVolume(volume);else publishCaseVolume(null,"需要「附近设备」权限才能读取或更改音量",false);
                return;
            }
            if(!ok){pendingToneEncoded=null;pendingRestore=false;updateTone(0,"需要「附近设备」权限才能写入盒音",false);return;}
            String encoded=pendingToneEncoded; boolean restore=pendingRestore; pendingToneEncoded=null; pendingRestore=false; startToneWrite(encoded,restore); return;
        }
        if(r!=PERMISSIONS)return;
        for(int v:g)if(v!=PackageManager.PERMISSION_GRANTED){publish("授权后可读取设备或扫描");return;}
        if(g.length>0)devicesAction(scanAfterGrant);
    }
    private void stopScan(){handler.removeCallbacks(finishScan);if(scanner!=null&&currentScan!=null)try{scanner.stopScan(currentScan);}catch(SecurityException ignored){}catch(Exception ignored){}currentScan=null;scanner=null;}
    @Override public void onBackPressed(){
        if(isDestroyed()){super.onBackPressed();return;}
        if(!"edit".equals(currentTab)){web.evaluateJavascript("window.navigate && navigate('edit')",null);return;}
        super.onBackPressed();
    }
    @Override protected void onStop(){super.onStop();if(currentScan!=null){stopScan();publish("扫描已停止");}if(!isDestroyed())web.evaluateJavascript("window.stopSound && stopSound()",null);}
    @Override protected void onDestroy() {
        handler.removeCallbacks(pairTimeout);
        try { unregisterReceiver(bondReceiver); } catch (Exception ignored) { }
        if (videoImport != null) {
            videoImport.interrupt();
            videoImport = null;
        }
        File file = importedMp3;
        importedMp3 = null;
        if (file != null) file.delete();
        if (isFinishing() && pendingArchive != null) pendingArchive.delete();
        stopScan();
        web.removeJavascriptInterface("Phone");
        web.destroy();
        super.onDestroy();
    }
}



