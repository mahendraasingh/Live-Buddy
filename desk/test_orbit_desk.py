"""Tests for Orbit Desk: pairing, signed and encrypted requests, and the agent bridge.
    pip install cryptography
    python -m unittest discover -s desk
(screen capture itself isn't tested here: a stand-in picture is encrypted and sent instead)."""
import base64
import hashlib
import hmac
import json
import os
import secrets
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from cryptography.hazmat.primitives import hashes

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import orbit_desk as desk  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(HERE, "orbit_desk.py")
NO_PROXY = urllib.request.build_opener(urllib.request.ProxyHandler({}))
CODE = "123456"  # a made-up pairing code, only for these tests

# Runs orbit_desk.py as if the cryptography add-on weren't installed
WITHOUT_CRYPTO = """
import runpy, sys
class NoCrypto:
    def find_spec(self, name, path=None, target=None):
        if name == "cryptography" or name.startswith("cryptography."):
            raise ImportError("No module named 'cryptography' (blocked for this test)")
sys.meta_path.insert(0, NoCrypto())
script = sys.argv[1]
sys.argv = sys.argv[1:]
runpy.run_path(script, run_name="__main__")
"""


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def hkdf(key, salt, info):
    return HKDF(algorithm=hashes.SHA256(), length=32, salt=salt, info=info).derive(key)


class Phone:
    """What Orbit does, written separately from orbit_desk.py from the protocol description, so the
    two are checked against each other (the real Kotlin code is checked end to end elsewhere)."""

    def __init__(self, test, device_id=None):
        self.test = test
        self.device_id = device_id or secrets.token_hex(16)
        self.auth = self.enc = None

    def pair(self, code=CODE):
        """Returns (status, answer) of the step that ended it; sets the keys when paired."""
        status, answer = self.begin()
        return self.confirm(code) if status == 200 else (status, answer)

    def begin(self):
        """Step 1: the key swap."""
        key = ec.generate_private_key(ec.SECP256R1())
        pub = key.public_key().public_bytes(serialization.Encoding.X962,
                                            serialization.PublicFormat.UncompressedPoint)
        nonce = secrets.token_bytes(16)
        status, answer = self.test.request("POST", "/pair", {
            "device_id": self.device_id, "phone_pub": base64.b64encode(pub).decode(),
            "phone_nonce": base64.b64encode(nonce).decode()})
        if status != 200:
            return status, answer
        self.test.assertEqual(sorted(answer), ["desk_nonce", "desk_pub"])  # no proof yet
        desk_pub = base64.b64decode(answer["desk_pub"])
        desk_nonce = base64.b64decode(answer["desk_nonce"])
        swapped = b"".join(len(p).to_bytes(4, "big") + p for p in
                           [self.device_id.encode(), pub, nonce, desk_pub, desk_nonce])
        shared = key.exchange(ec.ECDH(), ec.EllipticCurvePublicKey.from_encoded_point(ec.SECP256R1(), desk_pub))
        self.swapped = swapped
        self.secret = hkdf(shared, hashlib.sha256(swapped).digest(), b"orbit-desk v3")
        return status, answer

    def confirm(self, code=CODE):
        """Step 2: prove the code, then check the computer's proof."""
        swapped, secret = self.swapped, self.secret
        proof = hmac.new(code.encode(), b"phone" + swapped, hashlib.sha256).digest()
        status, answer = self.test.request("POST", "/pair/confirm", {
            "device_id": self.device_id, "phone_proof": base64.b64encode(proof).decode()})
        if status == 200:
            # The computer proves it knows the code too
            expected = hmac.new(code.encode(), b"desk" + swapped, hashlib.sha256).digest()
            self.test.assertEqual(base64.b64decode(answer["desk_proof"]), expected)
            self.auth, self.enc = hkdf(secret, None, b"auth"), hkdf(secret, None, b"enc")
        return status, answer

    def headers(self, path, method="GET", moment=None, nonce=None, body=b""):
        moment = str(int(time.time() if moment is None else moment))
        nonce = nonce or secrets.token_hex(16)
        text = "\n".join([method, path, moment, nonce, hashlib.sha256(body).hexdigest()]).encode()
        sig = hmac.new(self.auth, text, hashlib.sha256).hexdigest()
        return {"X-Orbit-Device": self.device_id, "X-Orbit-Time": moment, "X-Orbit-Nonce": nonce,
                "X-Orbit-Sig": sig}

    def get(self, path, headers=None):
        """(status, decrypted body or JSON error, raw answer headers)"""
        headers = headers or self.headers(path)
        status, raw, answer_headers = self.test.raw("GET", path, headers=headers)
        if status != 200:
            return status, json.loads(raw or b"{}"), answer_headers
        self.test.assertEqual(answer_headers.get("X-Orbit-Enc"), "1")
        self.test.assertEqual(answer_headers.get("Content-Type"), "application/octet-stream")
        plain = AESGCM(self.enc).decrypt(raw[:12], raw[12:], headers["X-Orbit-Sig"].encode())
        return status, plain, answer_headers

    def get_json(self, path):
        status, body, _ = self.get(path)
        return status, json.loads(body) if status == 200 else body


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class DeskTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.port = free_port()
        # A made-up home folder, so the real ~/.orbit_desk.json is never touched
        cls.home = tempfile.mkdtemp(prefix="orbit-desk-test-")
        desk.CONFIG = Path(cls.home) / ".orbit_desk.json"
        desk.State.code = CODE
        desk.State.port = cls.port
        desk.WAIT_SECONDS = 1.0  # short waits keep the tests quick
        desk.tolerant_console()  # so the suite passes on a computer whose window can't show "…"
        cls.server = desk.ThreadingHTTPServer(("0.0.0.0", cls.port), desk.Handler)
        cls.server.daemon_threads = True
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        shutil.rmtree(cls.home, ignore_errors=True)

    def setUp(self):
        with desk.State.news:
            desk.State.events = []
            desk.State.recent = []
        desk.State.agents_muted = False
        desk.State.orbit = {}
        desk.State.orbit_at = 0.0
        desk.State.wrong_codes = []
        desk.State.locked_until = 0.0
        desk.State.pending = {}
        if not hasattr(self, "orbit"):  # one paired phone for the tests that just need one
            type(self).orbit = Phone(self)
            self.assertEqual(self.orbit.pair()[0], 200)
        self.orbit.test = self

    # helpers
    def raw(self, method, path, body=None, headers=None, host="127.0.0.1"):
        """(status, body bytes, headers)"""
        data = json.dumps(body).encode() if body is not None else None
        req = urllib.request.Request(f"http://{host}:{self.port}{path}", data=data, method=method,
                                     headers=headers or {})
        try:
            with NO_PROXY.open(req, timeout=10) as r:
                return r.status, r.read(), r.headers
        except urllib.error.HTTPError as e:
            return e.code, e.read(), e.headers

    def request(self, method, path, body=None, headers=None, host="127.0.0.1"):
        status, data, _ = self.raw(method, path, body, headers, host)
        return status, json.loads(data or b"{}")

    def agent(self, method, path, body=None):
        return self.request(method, path, body, {"X-Orbit-Agent": "1", "Content-Type": "application/json"})

    def phone(self, since=0, boot="", **status):
        q = "&".join([f"since={since}", f"boot={boot}"] + [f"{k}={v}" for k, v in status.items()])
        return self.orbit.get_json(f"/events?{q}")

    # pairing
    def test_hello_needs_nothing(self):
        status, body = self.request("GET", "/hello")
        self.assertEqual((status, body["app"], body["version"]), (200, "orbit-desk", 3))

    def test_pairing_then_check(self):
        phone = Phone(self)
        status, answer = phone.pair()
        self.assertEqual(status, 200, answer)
        self.assertEqual(answer["name"], desk.State.name)
        status, body = phone.get_json("/check")
        self.assertEqual(status, 200)
        self.assertEqual((body["ok"], body["version"]), (True, 3))
        # The computer keeps the phone's secret in its settings file, readable only by you
        saved = json.loads(desk.CONFIG.read_text())
        self.assertEqual(len(base64.b64decode(saved["devices"][phone.device_id]["secret"])), 32)
        if os.name == "posix":
            self.assertEqual(os.stat(desk.CONFIG).st_mode & 0o777, 0o600)
        # ...and still knows it after a restart
        self.assertEqual(desk.load_devices()[phone.device_id], desk.State.devices[phone.device_id])

    def test_settings_file_keeps_the_code_and_is_private(self):
        desk.CONFIG.write_text(json.dumps({"code": "654321"}))
        if os.name == "posix":
            os.chmod(desk.CONFIG, 0o644)
        self.assertEqual(desk.load_code(False), "654321")
        desk.save_device("ab" * 16, bytes(32))
        saved = json.loads(desk.CONFIG.read_text())
        self.assertEqual(saved["code"], "654321")
        if os.name == "posix":
            self.assertEqual(os.stat(desk.CONFIG).st_mode & 0o777, 0o600)
        self.assertEqual(desk.forget_devices(), 1)
        self.assertEqual(json.loads(desk.CONFIG.read_text()), {"code": "654321"})

    def test_wrong_code(self):
        phone = Phone(self)
        status, answer = phone.pair("000000")
        self.assertEqual(status, 401)
        self.assertIn("pairing code is wrong", answer["error"])
        self.assertNotIn(phone.device_id, desk.State.devices)
        self.assertNotIn("desk_proof", answer)  # nothing to guess the code against
        self.assertEqual(desk.State.wrong_codes and len(desk.State.wrong_codes), 1)
        self.assertEqual(phone.confirm()[0], 410)  # one try per started pairing... then start again:
        status, _ = phone.pair()
        self.assertEqual(status, 200)

    def test_wrong_codes_lock_pairing_for_a_minute(self):
        for _ in range(5):
            self.assertEqual(Phone(self).pair("111111")[0], 401)
        status, answer = Phone(self).pair()  # even the right code, for a minute
        self.assertEqual(status, 429)
        self.assertIn("too many wrong codes", answer["error"])
        # A phone that's already paired doesn't use the code, so it keeps working
        self.assertEqual(self.orbit.get_json("/check")[0], 200)
        desk.State.locked_until = time.time() - 1
        self.assertEqual(Phone(self).pair()[0], 200)

    def test_re_pairing_replaces_the_old_secret(self):
        phone = Phone(self)
        phone.pair()
        old_auth = phone.auth
        self.assertEqual(phone.pair()[0], 200)
        self.assertNotEqual(phone.auth, old_auth)
        phone.auth = old_auth
        self.assertEqual(phone.get("/check")[0], 401)

    def test_pairing_expires(self):
        phone = Phone(self)
        real = desk.PAIR_SECONDS
        desk.PAIR_SECONDS = 0  # every started pairing is already too old
        try:
            status, answer = phone.pair()
        finally:
            desk.PAIR_SECONDS = real
        self.assertEqual(status, 410)
        self.assertIn("took too long", answer["error"])
        self.assertEqual(desk.State.wrong_codes, [])  # not a wrong code

    def test_odd_pairing_requests(self):
        good = {"device_id": secrets.token_hex(16),
                "phone_pub": base64.b64encode(b"\x04" + bytes(64)).decode(),  # not on the curve
                "phone_nonce": base64.b64encode(secrets.token_bytes(16)).decode()}
        self.assertEqual(self.request("POST", "/pair", good)[0], 400)
        self.assertEqual(self.request("POST", "/pair", dict(good, device_id="../../x"))[0], 400)
        self.assertEqual(self.request("POST", "/pair", [1, 2])[0], 400)
        status, _ = self.request("POST", "/pair/confirm", {"device_id": "nobody", "phone_proof": "x"})
        self.assertEqual(status, 410)

    # signed requests
    def test_old_code_header_is_refused(self):
        status, answer = self.request("GET", "/check", headers={"X-Orbit-Code": CODE})
        self.assertEqual(status, 426)
        self.assertIn("Orbit Desk was updated", answer["error"])
        for path in ("/screen", "/events?since=0"):
            self.assertEqual(self.request("GET", path, headers={"X-Orbit-Code": CODE})[0], 426)
        status, answer = self.request("GET", "/check")
        self.assertEqual(status, 401)
        self.assertIn("not paired", answer["error"])

    def test_unknown_device(self):
        stranger = Phone(self)
        stranger.auth = secrets.token_bytes(32)
        status, answer, _ = stranger.get("/check")
        self.assertEqual(status, 401)
        self.assertEqual(answer["error"], "not paired: pair again")

    def test_tampered_signature(self):
        headers = self.orbit.headers("/check")
        bad = dict(headers, **{"X-Orbit-Sig": headers["X-Orbit-Sig"][:-1] +
                               ("0" if headers["X-Orbit-Sig"][-1] != "0" else "1")})
        status, answer, _ = self.orbit.get("/check", bad)
        self.assertEqual(status, 401)
        self.assertIn("signature is wrong", answer["error"])
        # A signature for one request doesn't work for another (path and query are signed)
        status, _, _ = self.orbit.get("/events?since=0&wait=0", self.orbit.headers("/events?since=0&wait=1"))
        self.assertEqual(status, 401)
        status, _, _ = self.orbit.get("/screen", self.orbit.headers("/check"))
        self.assertEqual(status, 401)
        # ...and the time is signed too
        moved = dict(headers, **{"X-Orbit-Time": str(int(headers["X-Orbit-Time"]) + 1)})
        self.assertEqual(self.orbit.get("/check", moved)[0], 401)

    def test_replay(self):
        headers = self.orbit.headers("/check")
        self.assertEqual(self.orbit.get("/check", headers)[0], 200)
        status, answer, _ = self.orbit.get("/check", headers)
        self.assertEqual(status, 401)
        self.assertIn("already used", answer["error"])

    def test_clock_skew(self):
        status, answer, _ = self.orbit.get("/check", self.orbit.headers("/check", moment=time.time() - 600))
        self.assertEqual(status, 401)
        self.assertIn("10 minutes behind", answer["error"])
        self.assertIn("automatic date and time", answer["error"])
        status, answer, _ = self.orbit.get("/check", self.orbit.headers("/check", moment=time.time() + 300))
        self.assertIn("ahead of", answer["error"])
        # A minute off is fine
        self.assertEqual(self.orbit.get("/check", self.orbit.headers("/check", moment=time.time() - 60))[0], 200)

    # encrypted answers
    def test_screen_picture_is_encrypted(self):
        fake = b"\xff\xd8\xff\xe0 a stand-in JPEG " + secrets.token_bytes(2000)
        real_capture, real_gap = desk.capture, desk.MIN_SECONDS_BETWEEN
        desk.capture, desk.MIN_SECONDS_BETWEEN = (lambda monitor: fake), 0
        try:
            headers = self.orbit.headers("/screen")
            status, raw, answer_headers = self.raw("GET", "/screen", headers=headers)
            self.assertEqual(status, 200)
            self.assertNotIn(fake[20:60], raw)  # not readable on the way
            self.assertEqual(self.orbit.get("/screen")[1], fake)
            # Only the phone's key opens it, only for the request it answers, and only unchanged
            sig = headers["X-Orbit-Sig"].encode()
            self.assertEqual(desk.unseal(self.orbit.enc, raw, sig), fake)
            with self.assertRaises(InvalidTag):
                desk.unseal(self.orbit.enc, raw, self.orbit.headers("/screen")["X-Orbit-Sig"].encode())
            with self.assertRaises(InvalidTag):
                desk.unseal(secrets.token_bytes(32), raw, sig)
            changed = bytearray(raw)
            changed[40] ^= 1
            with self.assertRaises(InvalidTag):
                desk.unseal(self.orbit.enc, bytes(changed), sig)
            desk.State.paused = True
            self.assertEqual(self.orbit.get("/screen")[0], 423)
        finally:
            desk.capture, desk.MIN_SECONDS_BETWEEN = real_capture, real_gap
            desk.State.paused = False

    def test_news_is_encrypted(self):
        self.agent("POST", "/agent/notify", {"kind": "done", "message": "Secret project shipped"})
        headers = self.orbit.headers("/events?since=0&boot=&wait=0")
        status, raw, _ = self.raw("GET", "/events?since=0&boot=&wait=0", headers=headers)
