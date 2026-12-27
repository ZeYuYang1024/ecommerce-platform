"""Loopback MySQL packet relay for unencrypted, uncompressed Connector/J."""

import select
import socket
import socketserver
import threading


def packet(sock):
    def read(size):
        result = bytearray()
        while len(result) < size:
            data = sock.recv(size - len(result))
            if not data:
                raise EOFError
            result.extend(data)
        return result

    header = read(4)
    return header + read(int.from_bytes(header[:3], "little"))


class Connection(socketserver.BaseRequestHandler):
    def handle(self):
        client = self.request
        try:
            with socket.create_connection(
                ("127.0.0.1", self.server.db), timeout=30
            ) as db:
                for sock in (db, client):
                    sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                target = False
                while True:
                    for source in select.select([db, client], [], [])[0]:
                        frame = packet(source)
                        if source is db:
                            client.sendall(frame)
                            continue
                        if frame[4:5] == b"\x03":  # COM_QUERY
                            query = frame[5:].lower().replace(b"`", b"").strip()
                            if (
                                b"insert into message_outbox" in query
                                and b"order-created" in query
                            ):
                                target = True
                            if query.endswith((b"commit", b"rollback")):
                                if (
                                    target
                                    and query.endswith(b"commit")
                                    and self.server.mode
                                ):
                                    mode, self.server.mode = self.server.mode, None
                                    if mode == "after":
                                        db.sendall(frame)
                                        if packet(db)[4] != 0:
                                            raise RuntimeError(
                                                "COMMIT did not return OK"
                                            )
                                    self.server.hit.set()
                                    return
                                target = False
                        db.sendall(frame)
        except (EOFError, OSError):
            return


def start(db):
    server = socketserver.ThreadingTCPServer(("127.0.0.1", 0), Connection)
    server.daemon_threads = True
    server.db = db
    server.mode = None
    server.hit = threading.Event()
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server
