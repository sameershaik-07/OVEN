#!/usr/bin/env python3
"""Logging HTTP proxy used to see whether WebView makes its own requests.

It logs every request line and CONNECT target, then forwards the traffic.
Used for the Safe Browsing question and for observing WebView traffic.
"""
import argparse
import socket
import threading
import time

LOG_LOCK = threading.Lock()


def log(message):
    with LOG_LOCK:
        print(f"{time.strftime('%H:%M:%S')} {message}", flush=True)


def pump(src, dst):
    try:
        while True:
            data = src.recv(65536)
            if not data:
                break
            dst.sendall(data)
    except OSError:
        pass
    finally:
        try:
            dst.shutdown(socket.SHUT_WR)
        except OSError:
            pass


def read_head(conn):
    data = b""
    while b"\r\n\r\n" not in data and len(data) < 65536:
        chunk = conn.recv(4096)
        if not chunk:
            break
        data += chunk
    return data


def handle(conn, address):
    try:
        head = read_head(conn)
        if not head:
            return
        first = head.split(b"\r\n", 1)[0].decode("latin-1", "replace")
        log(f"from {address[0]}: {first}")

        parts = first.split()
        if len(parts) < 2:
            conn.close()
            return

        method, target = parts[0], parts[1]
        if method == "CONNECT":
            host, port = target.rsplit(":", 1)
            upstream = socket.create_connection((host, int(port)), timeout=15)
            conn.sendall(b"HTTP/1.1 200 Connection Established\r\n\r\n")
        else:
            if target.startswith("http://"):
                without_scheme = target[7:]
                hostport = without_scheme.split("/", 1)[0]
                host, _, port = hostport.partition(":")
                port = int(port or 80)
                upstream = socket.create_connection((host, port), timeout=15)
                upstream.sendall(head)
            else:
                conn.sendall(b"HTTP/1.1 400 Bad Request\r\n\r\n")
                conn.close()
                return

        threading.Thread(target=pump, args=(conn, upstream), daemon=True).start()
        threading.Thread(target=pump, args=(upstream, conn), daemon=True).start()
    except Exception as error:
        log(f"error: {error}")
        try:
            conn.close()
        except OSError:
            pass


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=8888)
    args = parser.parse_args()
    server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    server.bind(("127.0.0.1", args.port))
    server.listen(64)
    log(f"listening 127.0.0.1:{args.port}")
    while True:
        conn, address = server.accept()
        threading.Thread(target=handle, args=(conn, address), daemon=True).start()


if __name__ == "__main__":
    main()
