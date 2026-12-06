#!/usr/bin/env python3
"""Ten local SOCKS5 proxies for the M0 spike.

Each listener binds a different 127.0.0.x source address when it connects to
the test HTTP server. That gives every tab a distinct observed client address
without needing ten remote servers. This is a functional stand-in only; it is
not a real remote exit IP.
"""
import argparse
import socket
import struct
import threading
import time

LOG_LOCK = threading.Lock()


def log(message):
    with LOG_LOCK:
        print(f"{time.strftime('%H:%M:%S')} {message}", flush=True)


def recv_exact(conn, count):
    data = b""
    while len(data) < count:
        chunk = conn.recv(count - len(data))
        if not chunk:
            raise ConnectionError("peer closed")
        data += chunk
    return data


def relay(a, b):
    try:
        while True:
            data = a.recv(65536)
            if not data:
                break
            b.sendall(data)
    except OSError:
        pass
    finally:
        try:
            b.shutdown(socket.SHUT_WR)
        except OSError:
            pass


def handle(client, bind_ip, index):
    try:
        client.settimeout(30)
        version, methods = recv_exact(client, 2)
        if version != 5:
            return
        recv_exact(client, methods)
        client.sendall(b"\x05\x00")

        version, command, reserved, address_type = recv_exact(client, 4)
        if version != 5 or command != 1:
            client.sendall(b"\x05\x07\x00\x01\x00\x00\x00\x00\x00\x00")
            return

        if address_type == 1:
            host = socket.inet_ntoa(recv_exact(client, 4))
        elif address_type == 3:
            length = recv_exact(client, 1)[0]
            host = recv_exact(client, length).decode("idna")
        elif address_type == 4:
            host = socket.inet_ntop(socket.AF_INET6, recv_exact(client, 16))
        else:
            client.sendall(b"\x05\x08\x00\x01\x00\x00\x00\x00\x00\x00")
            return

        port = struct.unpack("!H", recv_exact(client, 2))[0]
        log(f"proxy {index:02d} {bind_ip} -> {host}:{port}")

        upstream = socket.create_connection(
            (host, port), timeout=15, source_address=(bind_ip, 0)
        )
        upstream.settimeout(30)
        client.sendall(b"\x05\x00\x00\x01\x00\x00\x00\x00\x00\x00")

        threading.Thread(target=relay, args=(client, upstream), daemon=True).start()
        threading.Thread(target=relay, args=(upstream, client), daemon=True).start()
    except Exception as error:
        log(f"proxy {index:02d} error: {error}")
        try:
            client.close()
        except OSError:
            pass


def listener(port, bind_ip, index):
    server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    server.bind(("127.0.0.1", port))
    server.listen(32)
    log(f"listening 127.0.0.1:{port}, source {bind_ip}")
    while True:
        client, _ = server.accept()
        threading.Thread(
            target=handle, args=(client, bind_ip, index), daemon=True
        ).start()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--first-port", type=int, default=11001)
    parser.add_argument("--count", type=int, default=10)
    parser.add_argument("--first-source", type=int, default=2)
    args = parser.parse_args()

    threads = []
    for index in range(args.count):
        port = args.first_port + index
        source = f"127.0.0.{args.first_source + index}"
        thread = threading.Thread(
            target=listener, args=(port, source, index + 1), daemon=True
        )
        thread.start()
        threads.append(thread)

    for thread in threads:
        thread.join()


if __name__ == "__main__":
    main()
