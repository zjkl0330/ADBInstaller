#!/usr/bin/env python3
"""模拟 adbd 的最小实现，用于校验 com.dsh.installer.AdbClient 的协议正确性。"""
import socket, struct, sys, os, base64

A_CNXN, A_AUTH, A_OPEN = 0x4E584E43, 0x48545541, 0x4E45504F
A_OKAY, A_CLSE, A_WRTE = 0x59414B4F, 0x45534C43, 0x45545257


def pkt(cmd, a0, a1, data=b""):
    chk = sum(data) & 0xFFFFFFFF
    return struct.pack("<6I", cmd, a0, a1, len(data), chk, cmd ^ 0xFFFFFFFF) + data


def recv_exact(conn, n):
    buf = b""
    while len(buf) < n:
        c = conn.recv(n - len(buf))
        if not c:
            return None
        buf += c
    return buf


def recv_pkt(conn):
    head = recv_exact(conn, 24)
    if head is None:
        return None
    cmd, a0, a1, ln, chk, magic = struct.unpack("<6I", head)
    if magic != cmd ^ 0xFFFFFFFF:
        print("!! magic mismatch", flush=True)
        return None
    data = recv_exact(conn, ln) if ln else b""
    if data is None:
        return None
    if (sum(data) & 0xFFFFFFFF) != chk:
        print("!! checksum mismatch", flush=True)
        return None
    return cmd, a0, a1, data


def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 15555
    srv = socket.socket()
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", port))
    srv.listen(1)
    print("listening", port, flush=True)
    conn, _ = srv.accept()
    print("accepted", flush=True)

    sync_buf = bytearray()
    shell_seen = []

    while True:
        p = recv_pkt(conn)
        if p is None:
            print("client gone", flush=True)
            break
        cmd, a0, a1, data = p

        if cmd == A_CNXN:
            print("CNXN", data, flush=True)
            conn.sendall(pkt(A_AUTH, 1, 0, os.urandom(20)))

        elif cmd == A_AUTH and a0 == 1:
            print("AUTH signature len=%d" % len(data), flush=True)
            conn.sendall(pkt(A_AUTH, 1, 0, os.urandom(20)))

        elif cmd == A_AUTH and a0 == 2:
            print("AUTH signature len=%d" % len(data), flush=True)
            conn.sendall(pkt(A_AUTH, 1, 0, os.urandom(20)))

        elif cmd == A_AUTH and a0 == 3:
            raw = base64.b64decode(data.split(b"\0")[0])
            bits, n0inv = struct.unpack("<II", raw[:8])
            ex = struct.unpack("<I", raw[520:524])[0]
            print("AUTH pubkey bits=%d n0inv=0x%08x e=%d len=%d"
                  % (bits, n0inv, ex, len(raw)), flush=True)
            conn.sendall(pkt(A_CNXN, 0x01000000, 256 * 1024, b"device::ro.product.name=fake;"))

        elif cmd == A_OPEN:
            svc = data.rstrip(b"\0").decode(errors="replace")
            print("OPEN local=%d svc=%r" % (a0, svc), flush=True)
            if svc.startswith("shell:"):
                conn.sendall(pkt(A_OKAY, 77, a0))
                if "install-create" in svc:
                    body = "Success: created install session [1234]\n"
                elif "install-write" in svc:
                    body = "Success: streamed data\n"
                elif "install-commit" in svc:
                    body = "Success\n"
                elif "install-write" in svc:
                    body = "Success: streamed\n"
                elif "install " in svc:
                    body = "Failure [INSTALL_FAILED_VERIFICATION_FAILURE]\n"
                elif "stat -c" in svc or "wc -c" in svc:
                    body = "307200\n"
                elif "uninstall" in svc:
                    body = "Success\n"
                else:
                    body = "ran\n"
                conn.sendall(pkt(A_WRTE, 77, a0, body.encode()))
                conn.sendall(pkt(A_CLSE, 77, a0))
                shell_seen.append(svc)
            elif svc.startswith("sync:"):
                conn.sendall(pkt(A_OKAY, 88, a0))
            else:
                conn.sendall(pkt(A_CLSE, 0, a0))

        elif cmd == A_WRTE:
            sync_buf += data
            conn.sendall(pkt(A_OKAY, a0, a1))
            if a1 == 88 and b"DONE" in sync_buf[-8:]:
                conn.sendall(pkt(A_WRTE, 88, a0, b"OKAY" + struct.pack("<I", 0)))

        elif cmd == A_CLSE:
            print("CLSE a0=%d a1=%d" % (a0, a1), flush=True)
            if a1 == 88:
                print("PUSH_COMPLETE bytes=%d" % len(sync_buf), flush=True)

    print("shell cmds:", shell_seen, flush=True)
    conn.close()
    srv.close()


if __name__ == "__main__":
    main()
