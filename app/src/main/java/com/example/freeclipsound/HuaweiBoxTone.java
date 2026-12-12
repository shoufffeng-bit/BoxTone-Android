package com.example.freeclipsound;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothSocket;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.Map;
import java.util.UUID;
import java.util.HashMap;
import java.util.function.Consumer;

/** 独立实现 BoxTone 项目使用的华为 MBB/SPP 盒音协议。 */
final class HuaweiBoxTone {
    static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    static final int SAMPLE_RATE = 16700;
    static final int MAX_PCM = 93520;
    static final int CUSTOM_ID = 100;
    private static final long CONNECT_TIMEOUT_MS = 7000;
    private static final long VOLUME_READ_TIMEOUT_MS = 12000;
    private static final long VOLUME_UPDATE_TIMEOUT_MS = 15000;

    interface Progress { void update(int percent, String message); }

    static String write(byte[] pcm, String target, Progress progress, DiagnosticLog.Operation trace) throws Exception {
        if (pcm == null || pcm.length == 0 || (pcm.length & 1) != 0 || pcm.length > MAX_PCM) {
            throw new IOException("音频必须是偶数长度，且不超过 2.8 秒");
        }
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            trace.event("bluetooth disabled_or_unavailable");
            throw new IOException("请先开启手机蓝牙");
        }
        BluetoothDevice device = resolveDevice(adapter, target, trace);
        if (device == null) throw new IOException("没有找到已配对的华为耳机，请先配对并打开盒盖");
        cancelDiscovery(adapter);
        progress.update(3, "正在连接耳机");
        BluetoothSocket socket = null;
        try {
            socket = connect(device, trace);
            Session session = new Session(socket.getInputStream(), socket.getOutputStream(), trace);
            progress.update(8, "正在检查耳机盒音能力");
            byte[] caps = queryCapabilities(session);
            int protocol = protocolVersion(caps);
            trace.event("firmware write_protocol=" + protocol);
            if (protocol == 0) throw new IOException("该耳机固件未报告盒音写入能力，未写入任何数据");
            byte[] currentStatus = queryToneStatus(session);
            byte[] currentSetting = field(currentStatus, 2);
            if (currentSetting == null || currentSetting.length != 12 || (currentSetting[0] & 255) != 1 || (currentSetting[1] & 255) != 1)
                throw new IOException("无法读取当前盒音设置，请先在华为智慧音频中开启开盒提示音");
            int volume = currentSetting[2] & 255;
            byte[] packageBytes = tonePackage(pcm, "Whistle", new byte[4]);
            progress.update(12, "正在请求耳机写入许可（协议 " + protocol + "）");
            trace.event("write request_permission");
            if (protocol == 2) {
                session.send(concat(hex("0901010101020200000301000601040904"), be32(packageBytes.length), hex("0a0100")));
            } else {
                session.send(hex("2bb6010101"));
            }
            byte[] accepted = session.waitFor(protocol == 2 ? 0x09 : 0x2b, protocol == 2 ? 0x01 : 0xb6, 10000);
            trace.event("write permission_reply");
            int acceptedType = protocol == 2 ? (accepted.length > 1 ? accepted[1] & 255 : -1) : intTlvByte(accepted, 1);
            if (acceptedType != 1) throw new IOException("耳机返回了无法识别的写入许可响应");
            int result = intBe(field(accepted, protocol == 2 ? 127 : 2));
            if (result != 100000) throw new IOException("耳机拒绝写入" + (result >= 0 ? "，错误码 " + result : "，响应格式无效"));
            if (protocol == 1) {
                byte[] mcu = field(accepted, 3);
                if (mcu == null || mcu.length != 2) throw new IOException("耳机未提供旧版盒音格式信息");
                packageBytes = tonePackage(pcm, "Whistle", concat(new byte[2], mcu));
            }
            // 参考实现先选中目标槽位再传数据，不在闪存收尾时重复发会偶发无回执的设置命令。
            setTone(session, CUSTOM_ID, true, volume, false);
            int chunkSize;
            if (protocol == 2) {
                progress.update(18, "正在建立写入通道");
                session.send(hex("0902"));
                byte[] channel = session.waitFor(0x09, 0x02, 10000);
                chunkSize = intBe16(field(channel, 3)) - 9;
                if (chunkSize < 1 || chunkSize > 16300) throw new IOException("耳机返回的分包大小无效");
                session.send(hex("0909010101"));
            } else {
                progress.update(18, "正在建立写入通道");
                session.send(concat(hex("2bb60101020204"), be32(packageBytes.length), hex("030100")));
                chunkSize = 0;
            }
            int sent = 0;
            boolean transferred = false;
            long deadline = SystemClock.elapsedRealtime() + 240000L;
            long finalConfirmDeadline = 0;
            while (!transferred) {
                long now = SystemClock.elapsedRealtime();
                boolean awaitingReceipt = finalConfirmDeadline != 0;
                if (awaitingReceipt && now >= finalConfirmDeadline) break;
                if (!awaitingReceipt && now >= deadline) {
                    throw new IOException("传输阶段超时：请保持盒盖打开，并让耳机与手机保持连接");
                }
                byte[] event;
                try {
                    long wait = awaitingReceipt ? finalConfirmDeadline - now : Math.min(20_000L, deadline - now);
                    event = session.readPayload(wait);
                } catch (IOException timeout) {
                    if (awaitingReceipt) break;
                    throw new IOException("等待耳机写入响应超时：请确认盒盖保持打开，并让耳机没有连接其他手机", timeout);
                }
                if (event.length < 2) continue;
                if (protocol == 2 && (event[0] & 255) != 0x09) continue;
                if (protocol == 1 && ((event[0] & 255) != 0x2b || (event[1] & 255) != 0xb6)) continue;
                int type = protocol == 2 ? event[1] & 255 : intTlvByte(event, 1);
                if (awaitingReceipt && (type == 3 || type == 4 || type == 5)) continue;
                if (type == 3 || type == 4) {
                    byte[] offsetField = field(event, protocol == 2 ? 1 : 2);
                    byte[] bitmapField = field(event, protocol == 2 ? 3 : 4);
                    if (offsetField == null || offsetField.length != 4 || bitmapField == null || bitmapField.length == 0) continue;
                    if (protocol == 1) {
                        byte[] size = field(event, 5);
                        if (size == null || size.length != 2) throw new IOException("耳机未提供有效分包大小");
                        chunkSize = intBe16(size);
                    }
                    if (chunkSize < 1 || chunkSize > 16300) throw new IOException("耳机返回的分包大小无效");
                    int offset = intBe(offsetField), bitmap = bitmapField[0] & 255;
                    for (int index = 0; index < 8; index++) {
                        int at = offset + index * chunkSize;
                        if ((bitmap & (1 << index)) != 0 || at >= packageBytes.length) continue;
                        int end = Math.min(at + chunkSize, packageBytes.length);
                        byte[] chunk = Arrays.copyOfRange(packageBytes, at, end);
                        if (protocol == 2) {
                            session.send(concat(hex("0904ff"), be32(offset), new byte[]{(byte) index}, chunk));
                        } else {
                            byte[] body = concat(hex("ff"), be32(offset), be16(chunk.length), new byte[]{(byte) index}, chunk);
                            session.send(concat(hex("2bb6010104"), fieldBytes(2, body)));
                        }
                        sent = Math.max(sent, end);
                    }
                    progress.update(18 + Math.min(72, sent * 72 / packageBytes.length), "正在传输盒音 " + Math.min(100, sent * 100 / packageBytes.length) + "%");
                } else if (type == 5) {
                    int percent;
                    boolean flashing;
                    if (protocol == 2) {
                        int total = intBe(field(event, 1));
                        int done = intBe(field(event, 2));
                        if (total <= 0 || done < 0) continue;
                        percent = (int) Math.min(100, done * 100L / total);
                        flashing = true;
                    } else {
                        byte[] update = field(event, 2);
                        if (update == null || update.length < 2) continue;
                        percent = Math.min(100, update[1] & 255);
                        flashing = (update[0] & 255) == 2;
                    }
                    if (flashing && percent == 100 && sent >= packageBytes.length) {
                        if (finalConfirmDeadline == 0) {
                            finalConfirmDeadline = SystemClock.elapsedRealtime() + 3000L;
                            progress.update(100, "写入进度已达 100%，请合盖后重新打开试听");
                        }
                    } else {
                        int bar = protocol == 2 ? 55 + percent * 40 / 100 : Math.max(20, Math.min(95, percent));
                        progress.update(bar, (flashing ? "耳机正在写入闪存 " : "正在传输盒音 ") + percent + "%");
                    }
                } else if (type == 10 && sent >= packageBytes.length) {
                    transferred = true;
                } else if (type == 6) {
                    if (protocol == 2 && !awaitingReceipt) {
                        progress.update(82, "耳机已收到数据，正在完成写入");
                        continue;
                    }
                    if (protocol == 1 && type == 6) {
                        int finalResult = intBe(field(event, 2));
                        if (finalResult != 1) throw new IOException("耳机未确认旧版盒音写入完成" + (finalResult >= 0 ? "，状态码 " + finalResult : ""));
                    }
                    transferred = true;
                } else if (type == 7) {
                    int error = intBe(field(event, protocol == 2 ? 127 : 2));
                    throw new IOException("耳机写入失败" + (error >= 0 ? "，错误码 " + error : ""));
                }
            }
            progress.update(96, "正在回读写入结果");
            try { Thread.sleep(300L); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException("操作被中断"); }
            byte[] verified = null;
            try { verified = field(queryReply(session, "write_verify", 1, "2bb4010110", 0xb4, 4000), 2); }
            catch (IOException e) { trace.failure("write verify", e); }
            if (verified != null && verified.length == 12) {
                int id = ((verified[9] & 255) << 8) | (verified[10] & 255);
                int selected = verified[11] & 255;
                int verifiedVolume = verified[2] & 255;
                trace.event("write verify id=" + id + " selected=" + selected + " volume=" + verifiedVolume);
                if (id != CUSTOM_ID || selected != 1) {
                    throw new IOException("写入已结束，但耳机返回的盒音槽位不一致，请重新写入");
                }
                String message = "已写入并确认新盒音，请合盖后重新打开试听";
                progress.update(100, message);
                return message;
            }
            String message = "写入已结束，未能回读确认，请合盖后重新打开试听";
            progress.update(100, message);
            return message;
        } finally {
            if (socket != null) try { socket.close(); } catch (IOException ignored) { }
        }
    }

    static void restore(String target, Progress progress, DiagnosticLog.Operation trace) throws Exception {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            trace.event("bluetooth disabled_or_unavailable");
            throw new IOException("请先开启手机蓝牙");
        }
        BluetoothDevice device = resolveDevice(adapter, target, trace);
        if (device == null) throw new IOException("没有找到已配对的华为耳机，请先配对并打开盒盖");
        cancelDiscovery(adapter);
        BluetoothSocket socket = null;
        try {
            progress.update(10, "正在连接耳机");
            socket = connect(device, trace);
            Session session = new Session(socket.getInputStream(), socket.getOutputStream(), trace);
            session.discardPendingInput();
            byte[] status = queryToneStatus(session);
            byte[] setting = field(status, 2);
            if (setting == null || setting.length != 12 || (setting[0] & 255) != 1 || (setting[1] & 255) != 1)
                throw new IOException("耳机当前盒音状态无效或已关闭");
            int volume = setting[2] & 255;
            if (volume == 0) volume = 8;
            trace.event("restore send_setting");
            setTone(session, 0, false, volume, true);
            byte[] verified = queryToneStatus(session);
            byte[] restored = field(verified, 2);
            if (restored == null || restored.length != 12 || (restored[0] & 255) != 1 || (restored[1] & 255) != 1 ||
                    (restored[2] & 255) == 0 || (((restored[9] & 255) << 8) | (restored[10] & 255)) != 0 || (restored[11] & 255) != 0)
                throw new IOException("耳机未确认恢复默认盒音，或盒音仍处于静音状态");
            progress.update(100, "已恢复默认开盖音");
        } finally {
            if (socket != null) try { socket.close(); } catch (IOException ignored) { }
        }
    }

    static int caseVolume(Integer requestedVolume, String target, Consumer<String> progress, DiagnosticLog.Operation trace) throws IOException {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            trace.event("bluetooth disabled_or_unavailable");
            throw new IOException("请先开启手机蓝牙");
        }
        BluetoothDevice device = resolveDevice(adapter, target, trace);
        if (device == null) throw new IOException("请先配对华为耳机并打开盒盖");
        if (requestedVolume != null && (requestedVolume < 0 || requestedVolume > 15)) {
            throw new IOException("请选择 0 至 15 档音量");
        }
        String label = targetName(device);
        progress.accept("正在连接" + label + "的盒音通道…");
        cancelDiscovery(adapter);
        try (BluetoothSocket socket = connect(device, trace)) {
            progress.accept("已连上" + label + "的盒音通道，正在等待充电盒回复…");
            Session session = new Session(socket.getInputStream(), socket.getOutputStream(), trace);
            byte[] status;
            try {
                status = BluetoothDeadline.run(socket, VOLUME_READ_TIMEOUT_MS,
                        "充电盒回复超时", () -> queryToneStatus(session));
            } catch (SocketTimeoutException e) {
                throw new IOException("已连上" + label + "的盒音通道，但充电盒没有回复。请将双耳放回盒内，合盖几秒再开盖重试。", e);
            } catch (IOException e) {
                throw new IOException("与" + label + "通信中断，未能读取充电盒。请重新打开盒盖后重试。", e);
            }
            byte[] setting = caseSetting(status, trace);
            int current = setting[2] & 255;
            if (requestedVolume == null || current == requestedVolume) return current;

            progress.accept("正在写入并确认充电盒音量…");
            return BluetoothDeadline.run(socket, VOLUME_UPDATE_TIMEOUT_MS,
                    "未能确认音量是否已修改，请先重新读取音量", () -> {
                        applyCaseVolume(session, setting, requestedVolume, trace);
                        return requestedVolume;
                    });
        }
    }

    private static void applyCaseVolume(Session session, byte[] setting, int requestedVolume, DiagnosticLog.Operation trace) throws IOException {
        byte[] changed = setting.clone();
        changed[2] = (byte) requestedVolume;
        trace.event("volume send_setting");
        session.send(concat(hex("2bb4010110"), fieldBytes(2, changed)));
        try {
            // Consume the set reply before querying the value stored on the device.
            session.waitFor(0x2b, 0xb4, 1500);
        } catch (SocketTimeoutException ignored) {
            trace.event("volume confirmation_timeout");
        }
        byte[] verified = caseSetting(queryToneStatus(session), trace);
        if ((verified[2] & 255) != requestedVolume
                || verified[0] != setting[0] || verified[1] != setting[1]
                || verified[9] != setting[9] || verified[10] != setting[10] || verified[11] != setting[11]) {
            trace.event("volume verification_mismatch");
            throw new IOException("耳机未确认音量已应用，请重新读取后试听");
        }
    }

    private static byte[] caseSetting(byte[] reply, DiagnosticLog.Operation trace) throws IOException {
        byte[] setting = field(reply, 2);
        if (setting == null || setting.length != 12 || (setting[2] & 255) > 15) {
            trace.event("volume unsupported_reply");
            throw new IOException("此耳机未返回可调节的开盖音量");
        }
        if (setting[0] != 1 || setting[1] != 1) {
            trace.event("volume tone_disabled");
            throw new IOException("请先在耳机设置中开启开盖提示音");
        }
        return setting;
    }

    private static void cancelDiscovery(BluetoothAdapter adapter) throws IOException {
        try { adapter.cancelDiscovery(); }
        catch (SecurityException e) { throw new IOException("蓝牙权限已撤销，请重新授权", e); }
    }

    private static BluetoothSocket connect(BluetoothDevice device, DiagnosticLog.Operation trace) throws IOException {
        boolean timedOut = false;
        IOException last = null;
        for (boolean secure : new boolean[]{true, false}) {
            String mode = secure ? "secure" : "fallback";
            trace.event("spp " + mode + " start");
            BluetoothSocket socket = null;
            boolean connected = false;
            try {
                socket = secure ? device.createRfcommSocketToServiceRecord(SPP_UUID)
                        : device.createInsecureRfcommSocketToServiceRecord(SPP_UUID);
                BluetoothSocket attempt = socket;
                BluetoothDeadline.run(attempt, CONNECT_TIMEOUT_MS, "蓝牙串口连接超时", () -> {
                    attempt.connect();
                    return null;
                });
                connected = true;
                trace.event("spp " + mode + " connected");
                return socket;
            } catch (SecurityException e) {
                trace.failure("spp " + mode, e);
                throw new IOException("蓝牙权限已撤销，请重新授权", e);
            } catch (IOException e) {
                trace.failure("spp " + mode, e);
                timedOut |= e instanceof SocketTimeoutException;
                last = e;
            } finally {
                if (!connected) BluetoothDeadline.close(socket);
            }
        }
        String reason = timedOut ? "连接盒音通道超时" : "无法连接盒音通道";
        throw new IOException(targetName(device) + reason + "。请暂停播放，让双耳留在盒内，合盖几秒再开盖重试。", last);
    }

    private static String targetName(BluetoothDevice device) throws IOException {
        try {
            String name = device.getName();
            return name == null || name.trim().isEmpty() ? "已配对耳机" : "「" + name + "」";
        } catch (SecurityException e) {
            throw new IOException("蓝牙权限已撤销，请重新授权", e);
        }
    }

    /** 按设备名称识别耳机系列，供自动选择与界面提示共用。 */
    // BoxTone DeviceSupport.SUPPORTED. Firmware capabilities are checked separately.
    enum Model {
        CLIP2("FreeClip 2", "BTFT0027"),
        BUDS6("FreeBuds 6", "BTFT0020"),
        PRO5("FreeBuds Pro 5", "BTFT0023"),
        BUDS7("FreeBuds 7", "BTFT0028");

        final String label;
        final java.util.regex.Pattern pattern;

        Model(String label, String code) {
            this.label = label;
            String name = label.replace(" ", "[\\s_-]*");
            pattern = java.util.regex.Pattern.compile("(?<![a-z0-9])(?:" + name + "|" + code
                    + ")(?![a-z0-9]|[\\s_-]+i\\b)", java.util.regex.Pattern.CASE_INSENSITIVE);
        }
    }

    static String modelLabel(String name) {
        if (name != null) for (Model model : Model.values()) {
            if (model.pattern.matcher(name).find()) return model.label;
        }
        return null;
    }

    static String familyOf(String name) {
        if (name == null) return "unknown";
        String label = modelLabel(name);
        if (label != null) return label.replace(" ", "").toLowerCase(Locale.ROOT);
        String normalized = name.toLowerCase(Locale.ROOT);
        String compact = normalized.replaceAll("[\\s-]+", "");
        if (compact.contains("freeclip")) return "freeclip";
        if (normalized.contains("huawei")) return "huawei";
        return "other";
    }

    static boolean looksSupported(String name) {
        return modelLabel(name) != null;
    }

    /** 用户手动指定了目标设备时必须使用该设备，否则回退到按名称自动匹配。 */
    private static BluetoothDevice resolveDevice(BluetoothAdapter adapter, String target, DiagnosticLog.Operation trace) throws IOException {
        if (target == null || target.trim().isEmpty()) {
            trace.event("target mode=auto");
            return findDevice(adapter, trace);
        }
        String address = target.trim();
        try {
            for (BluetoothDevice device : adapter.getBondedDevices()) {
                if (address.equals(device.getAddress())) {
                    trace.event("target mode=manual family=" + familyOf(device.getName()));
                    return device;
                }
            }
        } catch (SecurityException e) {
            throw new IOException("蓝牙权限已撤销，请重新授权", e);
        }
        trace.event("target mode=manual missing");
        throw new IOException("已选的耳机不在配对列表中，请在设备页重新选择盒音目标");
    }

    private static BluetoothDevice findDevice(BluetoothAdapter adapter, DiagnosticLog.Operation trace) throws IOException {
        try {
            Set<BluetoothDevice> paired = adapter.getBondedDevices();
            trace.event("paired count=" + paired.size() + " a2dp="
                    + (adapter.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothAdapter.STATE_CONNECTED));
            BluetoothDevice candidate = null;
            for (BluetoothDevice device : paired) {
                if (!looksSupported(device.getName())) continue;
                if (candidate != null) throw new IOException("匹配到多副耳机，请在设备页选择盒音目标");
                candidate = device;
                trace.event("candidate family=" + familyOf(device.getName()));
            }
            if (candidate == null) throw new IOException("未匹配到机型，请到设备页配对或手动选择已改名的耳机");
            return candidate;
        } catch (SecurityException e) {
            throw new IOException("蓝牙权限已撤销，请重新授权", e);
        }
    }

    private static byte[] queryCapabilities(Session session) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                return queryReply(session, "capabilities", attempt + 1, "2bb30101010e0100150100", 0xb3, 5000);
            } catch (IOException e) {
                last = e;
                if (attempt < 2) try { Thread.sleep(350L * (attempt + 1)); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException("操作被中断"); }
            }
        }
        throw new IOException("能力查询阶段超时：请确认耳机已配对、盒盖打开且没有连接其他手机", last);
    }

    private static byte[] queryToneStatus(Session session) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                return queryReply(session, "box_status", attempt + 1, "2bb4010110", 0xb4, 3500);
            } catch (IOException e) {
                last = e;
                if (attempt < 2) try { Thread.sleep(250L * (attempt + 1)); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException("操作被中断"); }
            }
        }
        if (last instanceof SocketTimeoutException) throw last;
        throw new IOException("无法查询盒音状态：请打开充电盒并确认耳机未连接其他手机", last);
    }
    private static byte[] queryReply(Session session, String stage, int attempt, String request,
                                     int command, long timeout) throws IOException {
        String label = stage + " attempt=" + attempt;
        session.trace.event(label + " request");
        try {
            session.send(hex(request));
        } catch (IOException e) {
            session.trace.failure(label + " send", e);
            throw e;
        }
        try {
            byte[] reply = session.waitFor(0x2b, command, timeout);
            session.trace.event(label + " reply");
            return reply;
        } catch (IOException e) {
            session.trace.failure(label + " wait_reply", e);
            throw e;
        }
    }

    private static void setTone(Session session, int id, boolean selected, int volume, boolean wait) throws IOException {
        byte[] setting = new byte[12];
        setting[0] = 1; setting[1] = 1; setting[2] = (byte) Math.max(0, Math.min(15, volume));
        setting[9] = (byte) ((id >> 8) & 255); setting[10] = (byte) (id & 255); setting[11] = (byte) (selected ? 1 : 0);
        byte[] command = concat(hex("2bb4010110"), fieldBytes(2, setting));
        session.send(command);
        if (wait) session.waitFor(0x2b, 0xb4, 4000);
    }

    private static int protocolVersion(byte[] caps) {
        byte[] v2 = field(caps, 21);
        if (v2 != null && v2.length >= 2 && (v2[1] & 255) == 1) return 2;
        byte[] v1 = field(caps, 14);
        if (v1 != null && v1.length >= 2 && (v1[1] & 255) == 1) return 1;
        return 0;
    }
    private static int intTlvByte(byte[] payload, int tag) {
        byte[] value = field(payload, tag);
        return value != null && value.length > 0 ? value[0] & 255 : -1;
    }
    private static byte[] be16(int value) { return new byte[]{(byte)(value >>> 8), (byte)value}; }

    static byte[] tonePackage(byte[] pcm, String name, byte[] mcu) throws Exception {
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        byte[] nameField = new byte[32];
        System.arraycopy(nameBytes, 0, nameField, 0, Math.min(nameBytes.length, 32));
        byte[] desc = new byte[10];
        putLe16(desc, 0, 15470);
        desc[2] = 0; desc[3] = 0x10; desc[4] = 0; desc[5] = 1;
        putLe32(desc, 6, pcm.length / 16);
        byte[] header = new byte[48];
        putLe16(header, 0, crc16(concat(desc, nameField)));
        System.arraycopy(desc, 0, header, 2, desc.length);
        putLe32(header, 12, SAMPLE_RATE);
        System.arraycopy(nameField, 0, header, 16, nameField.length);
        byte[] body = concat(header, pcm);
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(body);
        return concat(be32(body.length), digest, body, mcu == null || mcu.length != 4 ? new byte[4] : mcu);
    }

    static byte[] hex(String value) {
        byte[] result = new byte[value.length() / 2];
        for (int i = 0; i < result.length; i++) result[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        return result;
    }
    static byte[] concat(byte[]... arrays) { int n = 0; for (byte[] a : arrays) n += a.length; byte[] r = new byte[n]; int p = 0; for (byte[] a : arrays) { System.arraycopy(a, 0, r, p, a.length); p += a.length; } return r; }
    static byte[] be32(int value) { return new byte[]{(byte)(value >>> 24),(byte)(value >>> 16),(byte)(value >>> 8),(byte)value}; }
    static void putLe16(byte[] a, int p, int v) { a[p]=(byte)v; a[p+1]=(byte)(v>>>8); }
    static void putLe32(byte[] a, int p, int v) { a[p]=(byte)v; a[p+1]=(byte)(v>>>8); a[p+2]=(byte)(v>>>16); a[p+3]=(byte)(v>>>24); }
    static int intBe(byte[] a) { if (a == null || a.length != 4) return -1; return ((a[0]&255)<<24)|((a[1]&255)<<16)|((a[2]&255)<<8)|(a[3]&255); }
    static int intBe16(byte[] a) { return a == null || a.length != 2 ? -1 : ((a[0]&255)<<8)|(a[1]&255); }
    static byte[] fieldBytes(int tag, byte[] value) { return concat(new byte[]{(byte)tag, (byte)value.length}, value); }
    static byte[] field(byte[] data, int wanted) { if (data == null || data.length < 2) return null; int p = 2; while (p + 2 <= data.length) { int tag=data[p++]&255, len=data[p++]&255; if ((len&128)!=0) { if (p>=data.length) return null; len=((len&127)<<7)|(data[p++]&127); } if (p+len>data.length) return null; if (tag==wanted) return Arrays.copyOfRange(data,p,p+len); p+=len; } return null; }
    static int crc16(byte[] data) { int crc=0; for(byte b:data){ crc ^= (b&255)<<8; for(int i=0;i<8;i++) crc=(crc&0x8000)!=0?((crc<<1)^0x1021)&0xffff:(crc<<1)&0xffff; } return crc; }

    static final class Session {
        final InputStream in; final OutputStream out; byte[] fragments; int nextSequence;
        final DiagnosticLog.Operation trace;
        Session(InputStream in, OutputStream out, DiagnosticLog.Operation trace) {
            this.in = in;
            this.out = out;
            this.trace = trace;
        }
        void send(byte[] payload) throws IOException {
            if (payload.length <= 1018) { sendFrame(payload, 0, 0); return; }
            int chunk=1017, count=(payload.length+chunk-1)/chunk;
            for(int i=0;i<count;i++){ int from=i*chunk, to=Math.min(from+chunk,payload.length); int ctl=i==0?1:(i==count-1?3:2); sendFrame(Arrays.copyOfRange(payload,from,to),ctl,i); try{Thread.sleep(4);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("操作被中断");} }
        }
        void sendFrame(byte[] payload, int control, int sequence) throws IOException { int body=payload.length+(control==0?1:2); byte[] packet=new byte[body+5]; packet[0]=0x5a; packet[1]=(byte)(body>>>8); packet[2]=(byte)body; packet[3]=(byte)control; int p=4; if(control!=0)packet[p++]=(byte)sequence; System.arraycopy(payload,0,packet,p,payload.length); int crc=crc16(Arrays.copyOf(packet,body+3)); packet[body+3]=(byte)(crc>>>8); packet[body+4]=(byte)crc; out.write(packet); out.flush(); }
        void discardPendingInput() throws IOException {
            byte[] scratch = new byte[512];
            int idleRounds = 0;
            while (idleRounds < 3) {
                int available = in.available();
                if (available <= 0) {
                    idleRounds++;
                    try { Thread.sleep(20L); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("操作被中断"); }
                    continue;
                }
                int read = in.read(scratch, 0, Math.min(scratch.length, available));
                if (read < 0) throw new IOException("蓝牙连接已断开");
                idleRounds = 0;
            }
        }
        byte[] waitFor(int service,int command,long timeout) throws IOException {
            long end=SystemClock.elapsedRealtime()+timeout;
            while(SystemClock.elapsedRealtime()<end){
                byte[] p=readPayload(Math.max(1, end-SystemClock.elapsedRealtime()));
                if(p.length>=2&&(p[0]&255)==service&&(p[1]&255)==command)return p;
            }
            throw new SocketTimeoutException("耳机没有返回协议响应");
        }
        byte[] readPayload() throws IOException { return readPayload(30000); }
        byte[] readPayload(long timeout) throws IOException {
            long end=SystemClock.elapsedRealtime()+timeout;
            while(true){
                int first=readByte(end); while(first!=0x5a)first=readByte(end);
                int hi=readByte(end),lo=readByte(end);
                int body=((hi&255)<<8)|(lo&255); if(body<1||body>20000)continue;
                byte[] rest=readFully(body+2,end);
                byte[] frame=new byte[3+rest.length]; frame[0]=0x5a; frame[1]=(byte)hi; frame[2]=(byte)lo;
                System.arraycopy(rest,0,frame,3,rest.length); if(crc16(Arrays.copyOf(frame,frame.length))!=0)continue;
                int ctl=frame[3]&255;
                if(ctl==0)return Arrays.copyOfRange(frame,4,frame.length-2);
                int seq=frame[4]&255;
                if(ctl==1){fragments=Arrays.copyOfRange(frame,5,frame.length-2);nextSequence=1;}
                else if(fragments!=null&&seq==nextSequence){
                    fragments=concat(fragments,Arrays.copyOfRange(frame,5,frame.length-2)); nextSequence=(nextSequence+1)&255;
                    if(ctl==3){byte[] full=fragments;fragments=null;return full;}
                }
            }
        }
        int readByte(long end) throws IOException {
            while(SystemClock.elapsedRealtime()<end){
                int available=in.available();
                if(available>0){int v=in.read();if(v<0)throw new IOException("蓝牙连接已断开");return v;}
                try{Thread.sleep(15);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("操作被中断");}
            }
            throw new SocketTimeoutException("等待耳机响应超时");
        }
        byte[] readFully(int n,long end) throws IOException { byte[] b=new byte[n]; for(int p=0;p<n;p++)b[p]=(byte)readByte(end); return b; }
    }
}



