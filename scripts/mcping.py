import json, socket, struct, sys

def varint(n):
    out = b""
    while True:
        b = n & 0x7F
        n >>= 7
        out += bytes([b | (0x80 if n else 0)])
        if not n:
            return out

def read_varint(s):
    n = shift = 0
    while True:
        b = s.recv(1)[0]
        n |= (b & 0x7F) << shift
        if not b & 0x80:
            return n
        shift += 7

def ping(port, proto=-1):
    s = socket.create_connection(("127.0.0.1", port), timeout=8)
    host = b"localhost"
    hs = varint(0) + varint(proto & 0xFFFFFFFF if proto < 0 else proto) + varint(len(host)) + host + struct.pack(">H", port) + varint(1)
    s.sendall(varint(len(hs)) + hs)
    s.sendall(varint(1) + varint(0))
    read_varint(s)
    read_varint(s)
    n = read_varint(s)
    data = b""
    while len(data) < n:
        data += s.recv(n - len(data))
    s.close()
    return json.loads(data)

for port in map(int, sys.argv[1:]):
    try:
        r = ping(port)
        print(port, "OK", r["version"]["name"], "protocol", r["version"]["protocol"], "| players", r["players"]["online"], "/", r["players"]["max"])
    except Exception as e:
        print(port, "FAIL", repr(e))
