"""ffmpeg/0003: HTTPS streams verified against the system's certificates (run.sh tls).

usage: tls-check.py <tls-check program> <work folder>

The program is built against a desktop build of the AAR's FFmpeg with mbedtls, whose list of
the system's certificate folders run.sh sets to <work>/tls/apex, then <work>/tls/system (on
Android: Conscrypt's updatable copy, then /system/etc/security/cacerts). Each folder is written
as Android's are: one certificate a file, named by the hash of its subject, its printed form
followed by its PEM. Servers on this machine answer over HTTPS with certificates made here.

Checks (each a process of its own: the store is read once a process):
  1. a server whose certificate a trusted authority signed is opened and read;
  2. refused when that authority is not in the store (another one is);
  3. refused for a self-signed certificate;
  4. refused when the certificate names another host;
  5. with tls_verify 0 the untrusted server is read, as before (mpv's --tls-verify=no);
  6. Conscrypt's copy goes first: refused when it lacks the authority that /system has;
  7. refused, saying so, when no folder holds a certificate.
Without the patch FFmpeg's mbedtls has no store at all: check 1 is refused.
Exit status 0 = all passed.
"""
import http.server
import os
import shutil
import ssl
import subprocess
import sys
import threading

PROG, W = sys.argv[1], sys.argv[2]
T = os.path.join(W, "tls")
failures = 0


def result(name, ok, say):
    global failures
    print("%s %s: %s" % ("PASS" if ok else "FAIL", name, say), flush=True)
    if not ok:
        failures += 1


def openssl(*args):
    subprocess.run(["openssl"] + list(args), check=True, capture_output=True)


def authority(name):
    key, crt = os.path.join(T, name + ".key"), os.path.join(T, name + ".crt")
    openssl("req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", key, "-out", crt, "-days", "2",
            "-subj", "/CN=" + name, "-addext", "basicConstraints=critical,CA:TRUE", "-addext", "keyUsage=critical,keyCertSign")
    return key, crt


def server_cert(name, host, ca=None):
    key, crt, csr = (os.path.join(T, name + x) for x in (".key", ".crt", ".csr"))
    if ca is None:  # self-signed
        openssl("req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", key, "-out", crt, "-days", "2",
                "-subj", "/CN=" + host, "-addext", "subjectAltName=DNS:" + host)
        return key, crt
    ext = os.path.join(T, name + ".ext")
    with open(ext, "w") as f:
        f.write("subjectAltName=DNS:%s\nbasicConstraints=CA:FALSE\n" % host)
    openssl("req", "-newkey", "rsa:2048", "-nodes", "-keyout", key, "-out", csr, "-subj", "/CN=" + host)
    openssl("x509", "-req", "-in", csr, "-CA", ca[1], "-CAkey", ca[0], "-CAcreateserial", "-out", crt, "-days", "2", "-extfile", ext)
    return key, crt


def store(folder, *cas):
    """A folder as Android's: <subject hash>.0, the printed form, then the PEM."""
    path = os.path.join(T, folder)
    shutil.rmtree(path, ignore_errors=True)
    os.makedirs(path)
    for _, crt in cas:
        h = subprocess.run(["openssl", "x509", "-in", crt, "-noout", "-subject_hash_old"], check=True,
                           capture_output=True, text=True).stdout.strip()
        text = subprocess.run(["openssl", "x509", "-in", crt, "-noout", "-text"], check=True, capture_output=True, text=True).stdout
        with open(os.path.join(path, h + ".0"), "w") as f:
            f.write(text + open(crt).read())


def unstore(folder):
    shutil.rmtree(os.path.join(T, folder), ignore_errors=True)


def serve(cert):
    class Quiet(http.server.SimpleHTTPRequestHandler):
        def __init__(self, *a, **k):
            super().__init__(*a, directory=os.path.join(T, "www"), **k)

        def log_message(self, *a):
            pass

    httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Quiet)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(cert[1], cert[0])
    httpd.socket = ctx.wrap_socket(httpd.socket, server_side=True)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    return httpd.server_address[1]


def fetch(url, verify):
    r = subprocess.run([PROG, url, "1" if verify else "0"], capture_output=True, text=True, timeout=60)
    said = (r.stdout.strip() or r.stderr.strip()).splitlines()
    return r.returncode == 0, said[-1] if said else "", r.stderr


def main():
    shutil.rmtree(T, ignore_errors=True)
    os.makedirs(os.path.join(T, "www"))
    with open(os.path.join(T, "www", "stream.mkv"), "wb") as f:
        f.write(os.urandom(100000))
    ca, other = authority("Roxy Check CA"), authority("Another CA")
    signed = serve(server_cert("signed", "localhost", ca))
    alone = serve(server_cert("alone", "localhost"))
    good = "https://localhost:%d/stream.mkv" % signed

    unstore("apex")
    store("system", other, ca)
    ok, said, err = fetch(good, True)
    result("a certificate a trusted authority signed: opened and read", ok, said)

    store("system", other)
    ok, said, _ = fetch(good, True)
    result("refused when its authority is not in the system's store", not ok and "refused" in said, said)

    store("system", other, ca)
    ok, said, _ = fetch("https://localhost:%d/stream.mkv" % alone, True)
    result("refused for a self-signed certificate", not ok and "refused" in said, said)

    ok, said, _ = fetch("https://127.0.0.1:%d/stream.mkv" % signed, True)
    result("refused when the certificate names another host", not ok and "refused" in said, said)

    store("system", other)
    ok, said, _ = fetch(good, False)
    result("with tls_verify 0 an untrusted server is read, as before", ok, said)

    store("apex", other)
    store("system", ca)
    ok, said, _ = fetch(good, True)
    result("Conscrypt's copy goes first: refused when it lacks the authority /system has", not ok and "refused" in said, said)

    store("apex")
    store("system")
    ok, said, err = fetch(good, True)
    result("refused when no folder holds a certificate, and said", not ok and "No trusted certificates" in err, said)

    print("all passed" if not failures else "FAILED")
    return 1 if failures else 0


sys.exit(main())
