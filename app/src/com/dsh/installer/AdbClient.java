package com.dsh.installer;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.List;

import android.util.Base64;

/**
 * 极简 ADB 客户端：直连本机 adbd（127.0.0.1:5555 等），完成 RSA 认证后执行 shell 命令。
 * 用途：应用内静默调用 pm install / pm uninstall，完全不走系统安装确认界面。
 */
public class AdbClient {

    static final int A_CNXN = 0x4e584e43;
    static final int A_AUTH = 0x48545541;
    static final int A_OPEN = 0x4e45504f;
    static final int A_OKAY = 0x59414b4f;
    static final int A_CLSE = 0x45534c43;
    static final int A_WRTE = 0x45545257;

    static final int AUTH_TOKEN = 1;
    static final int AUTH_SIGNATURE = 2;
    static final int AUTH_RSAPUBLICKEY = 3;

    private static final int MAX_DATA = 256 * 1024;

    private Socket socket;
    private DataInputStream in;
    private OutputStream out;
    private int nextLocalId = 1;
    private RSAPrivateKey privKey;
    private String pubKeyAdb;

    /** 密钥保存目录；为 null 时用应用私有目录。JVM 联调时可注入。 */
    public java.io.File keyDir;

    public boolean connect(String host, int port, int timeoutMs) throws Exception {
        socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), timeoutMs);
        socket.setSoTimeout(timeoutMs);
        in = new DataInputStream(socket.getInputStream());
        out = socket.getOutputStream();

        send(A_CNXN, 0x01000000, MAX_DATA, "host::features=cmd,stat_v2".getBytes("UTF-8"));

        boolean signatureTried = false;
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            Pkt p = readPkt();
            if (p.cmd == A_CNXN) {
                socket.setSoTimeout(120000);
                return true;
            }
            if (p.cmd == A_AUTH && p.arg0 == AUTH_TOKEN) {
                ensureKey();
                if (!signatureTried) {
                    signatureTried = true;
                    Signature sig = Signature.getInstance("SHA1withRSA");
                    sig.initSign(privKey);
                    sig.update(p.data);
                    send(A_AUTH, AUTH_SIGNATURE, 0, sig.sign());
                } else {
                    send(A_AUTH, AUTH_RSAPUBLICKEY, 0,
                            (pubKeyAdb + " dsh@installer\0").getBytes("UTF-8"));
                }
                continue;
            }
        }
        throw new IOException("ADB 认证超时");
    }

    public boolean isConnected() {
        return socket != null && socket.isConnected() && !socket.isClosed();
    }

    public void close() {
        try { if (socket != null) socket.close(); } catch (IOException ignore) {}
        socket = null;
    }

    /** 执行一条 shell 命令，返回 [退出码不可知的] 输出文本。 */
    public String shell(String command) throws Exception {
        String service = "shell:" + command;
        int localId = nextLocalId++;
        send(A_OPEN, localId, 0, (service + "\0").getBytes("UTF-8"));

        boolean opened = false;
        int remoteId = 0;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        long deadline = System.currentTimeMillis() + 180000;

        while (System.currentTimeMillis() < deadline) {
            Pkt p;
            try {
                p = readPkt();
            } catch (EOFException e) {
                break;
            }
            if (p.cmd == A_OKAY) {
                // OKAY{arg0=remote-id, arg1=local-id}
                remoteId = p.arg0;
                opened = true;
                continue;
            }
            if (p.cmd == A_WRTE) {
                buf.write(p.data);
                remoteId = p.arg0;
                send(A_OKAY, p.arg0, p.arg1, new byte[0]);
                continue;
            }
            if (p.cmd == A_CLSE) {
                remoteId = p.arg0;
                break;
            }
            if (p.cmd == A_CNXN || p.cmd == A_AUTH) {
                continue;
            }
        }
        try { send(A_CLSE, remoteId, localId, new byte[0]); } catch (IOException ignore) {}
        if (!opened) throw new IOException("shell 通道未打开（adbd 拒绝该服务）");
        return new String(buf.toByteArray(), "UTF-8");
    }

    /**
     * 用标准 adb sync 协议推送文件（SEND/DATA/DONE），比 shell 内 base64 快一个数量级。
     * 响应同样是 WRTE 包，需要按包缓冲成流来读。
     */
    public void push(String localPath, String remotePath) throws Exception {
        File f = new File(localPath);
        if (!f.exists()) throw new IOException("本地文件不存在: " + localPath);
        FileInputStream fis = new FileInputStream(f);

        int localId = nextLocalId++;
        send(A_OPEN, localId, 0, "sync:\0".getBytes("UTF-8"));
        int remoteId = awaitOkay(localId, 30000);

        ChannelReader cr = new ChannelReader();

        // SEND 头
        byte[] pathBytes = (remotePath + ",644").getBytes("UTF-8");
        ByteArrayOutputStream req = new ByteArrayOutputStream();
        req.write("SEND".getBytes("US-ASCII"));
        writeIntLE(req, pathBytes.length);
        req.write(pathBytes);
        writeStream(req.toByteArray(), localId, remoteId);

        // DATA 分块：按 MAX_DATA 切，减少往返次数。
        // 每包都要等一次 OKAY，碎包会让大文件的往返次数翻几倍。
        byte[] buf = new byte[MAX_DATA];
        int n;
        long total = 0;
        while ((n = fis.read(buf)) > 0) {
            byte[] part = new byte[n];
            System.arraycopy(buf, 0, part, 0, n);
            ByteArrayOutputStream d = new ByteArrayOutputStream();
            d.write("DATA".getBytes("US-ASCII"));
            writeIntLE(d, n);
            d.write(part);
            writeStream(d.toByteArray(), localId, remoteId);
            total += n;
        }
        fis.close();

        ByteArrayOutputStream done = new ByteArrayOutputStream();
        done.write("DONE".getBytes("US-ASCII"));
        writeIntLE(done, 0);
        writeStream(done.toByteArray(), localId, remoteId);

        // 响应：4字节 tag + 4字节小端长度 + 消息体
        byte[] hdr = cr.read(8);
        String tag = new String(hdr, 0, 4, "US-ASCII");
        int len = (hdr[4] & 0xFF) | ((hdr[5] & 0xFF) << 8)
                | ((hdr[6] & 0xFF) << 16) | ((hdr[7] & 0xFF) << 24);
        byte[] msg = len > 0 ? cr.read(len) : new byte[0];

        try { send(A_CLSE, remoteId, localId, new byte[0]); } catch (IOException ignore) {}

        if (!"OKAY".equals(tag)) {
            throw new IOException("push 失败: " + new String(msg, "UTF-8")
                    + " (已传 " + total + " 字节)");
        }
    }

    /** 等待通道 OKAY。 */
    private int awaitOkay(int localId, int timeoutMs) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            Pkt p = readPkt();
            if (p.cmd == A_OKAY) return p.arg0;   // remote-id
            if (p.cmd == A_CLSE) throw new IOException("通道被对端关闭");
        }
        throw new IOException("等待通道 OKAY 超时");
    }

    /**
     * 把一段字节按 WRTE 包写入指定通道，并且**逐包等待对端 OKAY**。
     *
     * 这两点都必须做对，否则大文件必卡死：
     *
     *   1. arg0 必须是本通道的 localId（OPEN 时用的那个），不能拿
     *      nextLocalId 现分配一个 —— 那是给新通道发号用的，用它发 WRTE
     *      会让 adbd 认不出这条通道，把数据丢进未知通道。
     *
     *   2. 每发一个 WRTE 都要读回一个 OKAY 才能发下一个。adbd 有流控窗口，
     *      只发不收会把窗口占满；之后双方一个等数据、一个等确认，永久互等。
     *      小文件（几 MB）常常刚好塞进缓冲看不出来，包一大就必然卡住 ——
     *      这正是「小包能装、大包卡住」的直接原因。
     *
     * @param localId  本端通道 id（与 OPEN 时一致）
     * @param remoteId 对端通道 id（OPEN 的 OKAY 里给出的）
     */
    private void writeStream(byte[] payload, int localId, int remoteId) throws IOException {
        int off = 0;
        while (off < payload.length) {
            int n = Math.min(MAX_DATA, payload.length - off);
            byte[] part = new byte[n];
            System.arraycopy(payload, off, part, 0, n);
            send(A_WRTE, localId, remoteId, part);
            awaitWriteAck(localId, remoteId);
            off += n;
        }
    }

    /**
     * 等这一包 WRTE 的 OKAY 回执。
     *
     * 期间可能插进别的通道的消息（比如并发的 shell 会话），不能直接当成
     * 当前通道的回执吞掉：非本通道的 OKAY 忽略，WRTE 照常回 OKAY 后跳过，
     * CLSE 说明通道没了要立刻抛出。
     */
    private void awaitWriteAck(int localId, int remoteId) throws IOException {
        while (true) {
            Pkt p = readPkt();
            if (p.cmd == A_OKAY) {
                // arg1 是对端认的 local-id；匹配当前通道才算本包的回执
                if (p.arg1 == localId || p.arg0 == remoteId) return;
                continue;
            }
            if (p.cmd == A_WRTE) {
                // 别的通道发来的数据，回执后忽略（sync 通道下不该出现）
                try { send(A_OKAY, p.arg0, p.arg1, new byte[0]); } catch (IOException ignore) {}
                continue;
            }
            if (p.cmd == A_CLSE) {
                throw new IOException("写入过程中通道被关闭");
            }
        }
    }

    /** 把某通道收到的 WRTE 负载缓冲成连续字节流。 */
    private class ChannelReader {
        private ByteArrayOutputStream buf = new ByteArrayOutputStream();

        byte[] read(int need) throws IOException {
            while (buf.size() < need) {
                Pkt p = readPkt();
                if (p.cmd == A_WRTE) {
                    buf.write(p.data);
                    send(A_OKAY, p.arg0, p.arg1, new byte[0]);
                } else if (p.cmd == A_CLSE) {
                    throw new IOException("通道在响应完成前关闭，已收 " + buf.size() + " 字节");
                }
            }
            byte[] all = buf.toByteArray();
            byte[] out = new byte[need];
            System.arraycopy(all, 0, out, 0, need);
            buf.reset();
            if (all.length > need) buf.write(all, need, all.length - need);
            return out;
        }
    }

    // ---------- 底层封包 ----------

    private static class Pkt {
        int cmd, arg0, arg1;
        byte[] data;
    }

    private void send(int cmd, int arg0, int arg1, byte[] data) throws IOException {
        int len = data == null ? 0 : data.length;
        byte[] head = new byte[24];
        putInt(head, 0, cmd);
        putInt(head, 4, arg0);
        putInt(head, 8, arg1);
        putInt(head, 12, len);
        putInt(head, 16, checksum(data));
        putInt(head, 20, cmd ^ 0xFFFFFFFF);
        synchronized (AdbClient.this) {
            out.write(head);
            if (len > 0) out.write(data);
            out.flush();
        }
    }

    private Pkt readPkt() throws IOException {
        byte[] head = new byte[24];
        in.readFully(head);
        Pkt p = new Pkt();
        p.cmd = getInt(head, 0);
        p.arg0 = getInt(head, 4);
        p.arg1 = getInt(head, 8);
        int len = getInt(head, 12);
        int magic = getInt(head, 20);
        if (magic != (p.cmd ^ 0xFFFFFFFF)) throw new IOException("ADB 包魔数校验失败");
        if (len < 0 || len > 4 * 1024 * 1024) throw new IOException("ADB 包长度异常: " + len);
        p.data = new byte[len];
        if (len > 0) in.readFully(p.data);
        return p;
    }

    private static int checksum(byte[] d) {
        if (d == null) return 0;
        int s = 0;
        for (byte b : d) s += (b & 0xFF);
        return s;
    }

    private static void putInt(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >>> 8) & 0xFF);
        b[off + 2] = (byte) ((v >>> 16) & 0xFF);
        b[off + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    private static int getInt(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    // ---------- 密钥 ----------

    private void ensureKey() throws Exception {
        if (privKey != null) return;
        File dir = keyDir != null ? keyDir : Shim.app.getFilesDir();
        if (!dir.exists()) dir.mkdirs();
        File privF = new File(dir, "adbkey");
        File pubF = new File(dir, "adbkey.pub");

        if (privF.exists() && pubF.exists()) {
            byte[] pk = readAll(privF);
            KeyFactory kf = KeyFactory.getInstance("RSA");
            privKey = (RSAPrivateKey) kf.generatePrivate(new PKCS8EncodedKeySpec(pk));
            pubKeyAdb = new String(readAll(pubF), "UTF-8").trim();
            return;
        }

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp = kpg.generateKeyPair();
        privKey = (RSAPrivateKey) kp.getPrivate();
        RSAPublicKey pub = (RSAPublicKey) kp.getPublic();
        pubKeyAdb = encodeAdbPubkey(pub);

        FileOutputStream fo = new FileOutputStream(privF);
        fo.write(kp.getPrivate().getEncoded());
        fo.close();
        fo = new FileOutputStream(pubF);
        fo.write(pubKeyAdb.getBytes("UTF-8"));
        fo.close();
    }

    /** ADB 需要的 mincrypt RSAPublicKey 结构体，base64 后作为 AUTH 公钥。 */
    private static String encodeAdbPubkey(RSAPublicKey pub) throws Exception {
        BigInteger n = pub.getModulus();
        BigInteger e = pub.getPublicExponent();

        byte[] nLE = leBytes(n, 256);
        byte[] nLow = new byte[4];
        System.arraycopy(nLE, 0, nLow, 0, 4);
        BigInteger nLowInt = new BigInteger(1, reverse(nLow));
        // n0inv = -1 / N[0] (mod 2^32)
        BigInteger mod32 = BigInteger.ONE.shiftLeft(32);
        BigInteger inv = nLowInt.modInverse(mod32);
        long n0inv = mod32.subtract(inv).longValue() & 0xFFFFFFFFL;

        // rr = R^2 mod N, R = 2^2048
        BigInteger r = BigInteger.ONE.shiftLeft(2048);
        byte[] rrLE = leBytes(r.multiply(r).mod(n), 256);

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        writeIntLE(bos, 64);
        writeIntLE(bos, n0inv);
        bos.write(nLE);
        bos.write(rrLE);
        writeIntLE(bos, e.longValue());
        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
    }

    private static byte[] leBytes(BigInteger v, int size) {
        byte[] be = v.toByteArray();
        byte[] out = new byte[size];
        for (int i = 0; i < be.length && i < size; i++) out[i] = be[be.length - 1 - i];
        return out;
    }

    private static byte[] reverse(byte[] b) {
        byte[] r = new byte[b.length];
        for (int i = 0; i < b.length; i++) r[i] = b[b.length - 1 - i];
        return r;
    }

    private static void writeIntLE(ByteArrayOutputStream bos, long v) {
        bos.write((int) (v & 0xFF));
        bos.write((int) ((v >>> 8) & 0xFF));
        bos.write((int) ((v >>> 16) & 0xFF));
        bos.write((int) ((v >>> 24) & 0xFF));
    }

    static byte[] readAll(File f) throws IOException {
        InputStream is = new FileInputStream(f);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = is.read(b)) > 0) bos.write(b, 0, n);
        is.close();
        return bos.toByteArray();
    }

    /**
     * 候选端口。
     * 说明：dsh-go 的「ADB 自动连接」插件默认走 3455，
     * 传统 adb tcpip 是 5555，无线调试端口随机。
     * 因此这里优先 3455，并扫描范围补足随机端口。
     */
    public static List<Integer> defaultPorts() {
        List<Integer> ports = new ArrayList<Integer>();
        ports.add(3455);
        ports.add(5555);
        ports.add(5556);
        ports.add(5557);
        ports.add(37125);
        return ports;
    }

    /** 从 /proc/net/tcp 读出所有 LISTEN 端口，用于发现随机端口的 adbd。 */
    public static List<Integer> listenPorts() {
        List<Integer> out = new ArrayList<Integer>();
        java.util.Set<Integer> seen = new java.util.HashSet<Integer>();
        for (String f : new String[] { "/proc/net/tcp", "/proc/net/tcp6" }) {
            try {
                java.io.BufferedReader br = new java.io.BufferedReader(
                        new java.io.FileReader(f));
                String line;
                br.readLine(); // 表头
                while ((line = br.readLine()) != null) {
                    String[] p = line.trim().split("\\s+");
                    if (p.length < 4) continue;
                    if (!"0A".equals(p[3])) continue;   // 0A = LISTEN
                    String[] ap = p[1].split(":");
                    if (ap.length != 2) continue;
                    try {
                        int port = Integer.parseInt(ap[1], 16);
                        if (port > 0 && seen.add(port)) out.add(port);
                    } catch (Throwable ignore) {}
                }
                br.close();
            } catch (Throwable ignore) {}
        }
        return out;
    }
}
