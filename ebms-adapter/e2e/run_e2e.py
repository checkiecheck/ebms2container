#!/usr/bin/env python3
"""
E2E-test tegen een draaiende stack (orchestrator :8080, cpa-service :8081, RabbitMQ :15672).

Dekt berichtrouting (inbound -> per-service queue, outbound -> partner) en de ACK-/signaalcontroles.
Een ingebouwde mock-partner (ILT) ontvangt uitgaand verkeer en asynchrone ACK's van de orchestrator.
Eigen partij = Bult (00000000000101010101); ketenpartner = ILT (00000001851407742000).

Gebruik:  python3 e2e/run_e2e.py        (alleen Python 3 stdlib)
"""
import base64, json, os, re, sys, threading, time, urllib.error, urllib.request, uuid
from http.server import BaseHTTPRequestHandler, HTTPServer

ORCH = os.environ.get("ORCH_URL", "http://localhost:8080")
CPA = os.environ.get("CPA_URL", "http://localhost:8081")
RMQ = os.environ.get("RMQ_URL", "http://localhost:15672")
RMQ_AUTH = os.environ.get("RMQ_AUTH", "ebms_amqp:secret_amqp")
VHOST = os.environ.get("RMQ_VHOST", "ebms")
MOCK_PORT = int(os.environ.get("MOCK_PORT", "9099"))

OWN = "00000000000101010101"       # Bult
PARTNER = "00000001851407742000"   # ILT
STRANGER = "00000000000000000003"
CPA_ID = "CPA-BULT-ILENT-MAIN-001"
SERVICE = "http://test.ilent.nl/services/TestService"
EB = "http://www.oasis-open.org/committees/ebxml-msg/schema/msg-header-2_0.xsd"
SOAP = "http://schemas.xmlsoap.org/soap/envelope/"
SYS_SERVICE = "urn:oasis:names:tc:ebxml-msg:service"
FIXTURE = os.path.join(os.path.dirname(__file__), "..", "cpa-service", "src", "test", "resources",
                       "cpa", "CPA-BULT-ILENT-MAIN-001.xml")
RUN = uuid.uuid4().hex[:8]

# ── mock-partner ──────────────────────────────────────────────────────────────
received = []  # body als tekst
raw_requests = []  # (content_type, bytes) - voor multipart-controles


class Partner(BaseHTTPRequestHandler):
    def do_POST(self):
        raw = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        raw_requests.append((self.headers.get("Content-Type", ""), raw))
        body = raw.decode("utf-8", "replace")
        received.append(body)
        ping = re.search(r"<eb:Action>Ping</eb:Action>.*?<eb:MessageId>([^<]+)</eb:MessageId>", body, re.S)
        if ping:  # echte partner met syncReplyMode=none antwoordt later met een losse Pong
            threading.Thread(target=send_async_pong, args=(ping.group(1),), daemon=True).start()
        self.send_response(204)  # lege respons: geen synchrone ACK
        self.end_headers()

    def log_message(self, *a):
        pass


def send_async_pong(ping_id):
    time.sleep(0.5)
    h = message_header(f"pong-{uuid.uuid4().hex[:8]}", PARTNER, OWN, "Pong", service=SYS_SERVICE,
                       service_type=None, ref=ping_id)
    post(envelope(h))


def start_mock():
    srv = HTTPServer(("0.0.0.0", MOCK_PORT), Partner)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv


# ── HTTP-hulpjes ──────────────────────────────────────────────────────────────
def http(method, url, body=None, headers=None, auth=None):
    req = urllib.request.Request(url, data=body.encode() if isinstance(body, str) else body,
                                 method=method, headers=headers or {})
    if auth:
        req.add_header("Authorization", "Basic " + base64.b64encode(auth.encode()).decode())
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            return r.status, r.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace")


def rmq(method, path, body=None):
    s, b = http(method, f"{RMQ}/api/{path}", json.dumps(body) if body is not None else None,
                {"Content-Type": "application/json"}, RMQ_AUTH)
    return s, (json.loads(b) if b.strip().startswith(("{", "[")) else b)


def wait_for(fn, timeout=20, interval=0.5):
    end = time.time() + timeout
    while time.time() < end:
        v = fn()
        if v:
            return v
        time.sleep(interval)
    return fn()


def message(mid, direction):
    s, b = http("GET", f"{ORCH}/api/admin/messages?size=200&direction={direction}")
    for m in json.loads(b).get("content", []):
        if m["messageId"] == mid:
            return m
    return None


def status(mid, direction):
    m = message(mid, direction)
    return m["status"] if m else None


def inbound_queue_depth():
    s, qs = rmq("GET", f"queues/{VHOST}")
    return sum(q.get("messages", 0) for q in qs if q["name"].startswith("ebms.inbound.svc.")
               and "testservice" in q["name"].lower()) if s == 200 else -1


# ── SOAP-bouwers ──────────────────────────────────────────────────────────────
def envelope(header_inner, body=""):
    return (f'<SOAP-ENV:Envelope xmlns:SOAP-ENV="{SOAP}" xmlns:eb="{EB}">'
            f'<SOAP-ENV:Header>{header_inner}</SOAP-ENV:Header><SOAP-ENV:Body>{body}</SOAP-ENV:Body>'
            f'</SOAP-ENV:Envelope>')


def message_header(mid, frm, to, action, service=SERVICE, service_type="string", cpa=CPA_ID,
                   ref=None):
    stype = f' eb:type="{service_type}"' if service_type else ""
    refxml = f"<eb:RefToMessageId>{ref}</eb:RefToMessageId>" if ref else ""
    return (f'<eb:MessageHeader SOAP-ENV:mustUnderstand="1" eb:version="2.0">'
            f'<eb:From><eb:PartyId>{frm}</eb:PartyId></eb:From>'
            f'<eb:To><eb:PartyId>{to}</eb:PartyId></eb:To>'
            f'<eb:CPAId>{cpa}</eb:CPAId><eb:ConversationId>conv-{mid}</eb:ConversationId>'
            f'<eb:Service{stype}>{service}</eb:Service><eb:Action>{action}</eb:Action>'
            f'<eb:MessageData><eb:MessageId>{mid}</eb:MessageId>'
            f'<eb:Timestamp>{time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())}</eb:Timestamp>'
            f'{refxml}</eb:MessageData></eb:MessageHeader>')


def business(mid, action, ack=False, frm=PARTNER, to=OWN, cpa=CPA_ID):
    ackreq = ('<eb:AckRequested SOAP-ENV:mustUnderstand="1" eb:signed="false"/>' if ack else "")
    return envelope(message_header(mid, frm, to, action, cpa=cpa) + ackreq,
                    f'<p:Payload xmlns:p="urn:e2e">{mid}</p:Payload>')


def ack_xml(ref, frm=PARTNER, to=OWN, cpa=CPA_ID):
    mid = f"ack-{uuid.uuid4().hex[:8]}"
    h = message_header(mid, frm, to, "Acknowledgment", service=SYS_SERVICE, service_type=None, cpa=cpa)
    return envelope(h + f'<eb:Acknowledgment SOAP-ENV:mustUnderstand="1">'
                        f'<eb:Timestamp>{time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())}</eb:Timestamp>'
                        f'<eb:RefToMessageId>{ref}</eb:RefToMessageId></eb:Acknowledgment>')


def message_error_xml(ref, frm=PARTNER, to=OWN):
    h = message_header(f"err-{uuid.uuid4().hex[:8]}", frm, to, "MessageError", service=SYS_SERVICE,
                       service_type=None, ref=ref)
    err = ('<eb:ErrorList SOAP-ENV:mustUnderstand="1" eb:highestSeverity="Error">'
           '<eb:Error eb:errorCode="ValueNotRecognized" eb:severity="Error">'
           '<eb:Description xml:lang="en">e2e</eb:Description></eb:Error></eb:ErrorList>')
    return envelope(h + err)


def ping_xml(mid):
    return envelope(message_header(mid, PARTNER, OWN, "Ping", service=SYS_SERVICE, service_type=None))


def post(xml, oin=PARTNER):
    h = {"Content-Type": "text/xml; charset=UTF-8", "SOAPAction": '"ebXML"'}
    if oin:
        h["X-Forwarded-Client-OIN"] = oin
    return http("POST", f"{ORCH}/services/ebms", xml, h)


def publish_outbound(mid, action, attachments=None):
    payload = {"messageId": mid, "payloadRef": f"s3://e2e/{mid}.xml", "payloadContentType": "application/xml",
               "header": {"cpaId": CPA_ID, "conversationId": f"conv-{mid}",
                          "from": [{"value": OWN, "type": "urn:osb:oin"}],
                          "to": [{"value": PARTNER, "type": "urn:osb:oin"}],
                          "service": {"value": SERVICE, "type": "string"}, "action": action,
                          "messageInfo": {"messageId": mid,
                                          "timestamp": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())}}}
    if attachments:
        payload["attachments"] = attachments
    s, r = rmq("POST", f"exchanges/{VHOST}/ebms.exchange/publish",
               {"properties": {"content_type": "application/json", "delivery_mode": 2},
                "routing_key": "outbound", "payload": json.dumps(payload), "payload_encoding": "string"})
    assert s == 200 and r.get("routed"), f"publish mislukt: {s} {r}"


def partner_got(substr):
    return any(substr in b for b in received)


# ── multipart ────────────────────────────────────────────────────────────────
PAYLOAD_STORE = os.environ.get("PAYLOAD_STORE")  # zelfde map als EBMS_PAYLOAD_STORE_PATH van de orchestrator
XLINK = "http://www.w3.org/1999/xlink"


def multipart(envelope_xml, parts):
    """parts: [(content_id, content_type, bytes)] -> (content_type, body); binair, zonder Content-Transfer-Encoding."""
    b = f"----=_e2e_{uuid.uuid4().hex}"
    out = bytearray()
    out += (f"--{b}\r\nContent-Type: text/xml; charset=UTF-8\r\nContent-ID: <root@e2e>\r\n\r\n").encode()
    out += envelope_xml.encode("utf-8") + b"\r\n"
    for cid, ctype, data in parts:
        out += f"--{b}\r\nContent-Type: {ctype}\r\nContent-ID: <{cid}>\r\n\r\n".encode() + data + b"\r\n"
    out += f"--{b}--\r\n".encode()
    return f'multipart/related; type="text/xml"; boundary="{b}"; start="<root@e2e>"', bytes(out)


def manifest(cids):
    refs = "".join(f'<eb:Reference xmlns:xlink="{XLINK}" xlink:type="simple" xlink:href="cid:{c}"/>' for c in cids)
    return f'<eb:Manifest eb:version="2.0">{refs}</eb:Manifest>'


def post_raw(content_type, body, oin=PARTNER):
    h = {"Content-Type": content_type, "SOAPAction": '"ebXML"'}
    if oin:
        h["X-Forwarded-Client-OIN"] = oin
    return http("POST", f"{ORCH}/services/ebms", body, h)


def multipart_business(mid, cids, parts):
    env = envelope(message_header(mid, PARTNER, OWN, "TestUnsignedNoAck"), manifest(cids))
    return multipart(env, parts)


def split_parts(content_type, body):
    """Eenvoudige parser voor de controle op de mock-partner: geeft [(content_id, bytes)] voor de bijlagen."""
    boundary = re.search(r'boundary="?([^";]+)"?', content_type).group(1).encode()
    result = []
    for chunk in body.split(b"--" + boundary)[1:-1]:
        head, _, data = chunk.lstrip(b"\r\n").partition(b"\r\n\r\n")
        cid = re.search(rb"Content-ID:\s*<([^>]+)>", head, re.I)
        result.append((cid.group(1).decode() if cid else None, data[:-2] if data.endswith(b"\r\n") else data))
    return result[1:]  # eerste deel is de SOAP-envelop


# ── testraamwerk ──────────────────────────────────────────────────────────────
results = []


def check(name, fn):
    try:
        ok, detail = fn()
    except Exception as e:  # noqa: BLE001
        ok, detail = False, f"exception: {e!r}"
    if ok is None:  # voorwaarde niet aanwezig: overslaan, geen fout
        print(f"  [SKIP] {name}  -> {detail}")
        return
    results.append((name, ok, detail))
    print(f"  [{'PASS' if ok else 'FAIL'}] {name}" + ("" if ok else f"  -> {detail}"))


def setup_cpa():
    xml = open(FIXTURE, encoding="utf-8").read()
    xml = re.sub(r'tp:uri="https://api-acc\.resources\.ilent\.nl/ebms/v2"',
                 f'tp:uri="http://localhost:{MOCK_PORT}/ebms"', xml)
    body = json.dumps({"cpaId": CPA_ID, "version": "1.0", "description": "e2e", "status": "ACTIVE",
                       "cpaXml": xml})
    h = {"Content-Type": "application/json"}
    s, b = http("POST", f"{CPA}/api/cpa", body, h)
    if s == 409 or (s >= 400 and "bestaat" in b.lower()):
        s, b = http("PUT", f"{CPA}/api/cpa/{CPA_ID}", body, h)
    assert s in (200, 201), f"CPA laden mislukt: {s} {b[:300]}"
    http("PATCH", f"{CPA}/api/cpa/{CPA_ID}/status", '{"status":"ACTIVE"}', h)


def main():
    start_mock()
    setup_cpa()
    print(f"E2E run {RUN} (eigen partij {OWN}, partner {PARTNER})")

    print("\nInbound routering")
    mid = f"in-rm-{RUN}"
    q0 = inbound_queue_depth()

    def inbound_rm():
        s, b = post(business(mid, "TestUnsignedWithAck", ack=True))
        st = wait_for(lambda: status(mid, "INBOUND") == "DELIVERED")
        return s in (200, 202, 204) and st, f"http={s} status={status(mid, 'INBOUND')} body={b[:160]}"
    check("RM-bericht ontvangen, gerouteerd en DELIVERED", inbound_rm)
    check("bericht staat op de per-service queue",
          lambda: (bool(wait_for(lambda: inbound_queue_depth() > q0)), f"queue {q0}->{inbound_queue_depth()}"))
    check("asynchrone ACK naar de partner verstuurd (RefToMessageId)",
          lambda: (bool(wait_for(lambda: any(mid in b and "Acknowledgment" in b for b in received))),
                   f"partner kreeg {len(received)} berichten"))

    mid2 = f"in-be-{RUN}"
    n = len(received)
    check("BE-bericht gerouteerd, geen ACK", lambda: (
        post(business(mid2, "TestUnsignedNoAck"))[0] in (200, 202, 204)
        and bool(wait_for(lambda: status(mid2, "INBOUND") == "DELIVERED"))
        and not any(mid2 in b for b in received[n:]), f"status={status(mid2, 'INBOUND')}"))

    q1 = inbound_queue_depth()
    check("duplicaat wordt niet opnieuw gepubliceerd", lambda: (
        post(business(mid, "TestUnsignedWithAck", ack=True))[0] in (200, 202, 204)
        and inbound_queue_depth() == q1, f"queue {q1}->{inbound_queue_depth()}"))

    mid3 = f"in-bad-action-{RUN}"
    q2 = inbound_queue_depth()
    check("onbekende action wordt geweigerd (ValueNotRecognized)", lambda: (
        "ValueNotRecognized" in post(business(mid3, "NietInCpa"))[1] and inbound_queue_depth() == q2,
        f"status={status(mid3, 'INBOUND')}"))

    mid4 = f"in-spoof-{RUN}"
    check("gespoofde mTLS-OIN wordt geweigerd", lambda: (
        "SecurityFailure" in post(business(mid4, "TestUnsignedNoAck"), oin=STRANGER)[1]
        and status(mid4, "INBOUND") != "DELIVERED", f"status={status(mid4, 'INBOUND')}"))
    mid5 = f"in-nooin-{RUN}"
    check("ontbrekende X-Forwarded-Client-OIN wordt geweigerd", lambda: (
        "SecurityFailure" in post(business(mid5, "TestUnsignedNoAck"), oin=None)[1]
        and status(mid5, "INBOUND") != "DELIVERED", f"status={status(mid5, 'INBOUND')}"))
    ping_id = f"ping-{RUN}"
    # De CPA schrijft syncReplyMode=none voor: de Pong komt asynchroon bij de partner aan.
    check("Ping -> asynchrone Pong naar de partner (RefToMessageId)", lambda: (
        post(ping_xml(ping_id))[0] in (200, 202, 204)
        and bool(wait_for(lambda: any(ping_id in b and "Pong" in b for b in received))),
        f"partner kreeg {len(received)} berichten"))

    def admin_ping():
        s, b = http("POST", f"{ORCH}/api/admin/cpa/{CPA_ID}/partners/{PARTNER}/ping",
                    json.dumps({"fromPartyId": OWN}), {"Content-Type": "application/json"})
        r = json.loads(b)
        if r.get("errorCode") == "INVALID_SENDER":
            return None, "geen eigen identiteit (KEYSTORE_PATH met OIN in subject serialNumber)"
        return bool(r.get("success")) and "asynchroon" in r.get("message", ""), f"http={s} {r}"
    check("Admin-ping met partner die async antwoordt -> geen fout, Pong zichtbaar", admin_ping)

    print("\nMultipart (bijlagen)")
    import hashlib
    pdf = os.urandom(2 * 1024 * 1024)
    cid = f"pdf-{RUN}@e2e"
    mid_mp = f"in-mp-{RUN}"

    def inbound_multipart():
        ct, body = multipart_business(mid_mp, [cid], [(cid, "application/pdf", pdf)])
        s, b = post_raw(ct, body)
        ok = s in (200, 202, 204) and bool(wait_for(lambda: status(mid_mp, "INBOUND") == "DELIVERED"))
        if ok and PAYLOAD_STORE:
            digest = hashlib.sha256(pdf).hexdigest()[:12]
            path = os.path.join(PAYLOAD_STORE, f"inbound_{mid_mp}", f"0-{digest}")
            ok = os.path.isfile(path) and open(path, "rb").read() == pdf
        return ok, f"http={s} status={status(mid_mp, 'INBOUND')} body={b[:160]}"
    check("multipart-bericht met PDF: bijlage opgeslagen (identieke bytes) en gerouteerd", inbound_multipart)

    def manifest_without_part():
        mid = f"in-mp-bad-{RUN}"
        ct, body = multipart_business(mid, ["ontbreekt@e2e"], [])
        s, b = post_raw(ct, body)
        return "MimeProblem" in b and status(mid, "INBOUND") != "DELIVERED", f"http={s} {b[:160]}"
    check("manifest zonder bijbehorend MIME-deel wordt geweigerd (MimeProblem)", manifest_without_part)

    def outbound_multipart():
        if not PAYLOAD_STORE:
            return None, "zet PAYLOAD_STORE (= EBMS_PAYLOAD_STORE_PATH van de orchestrator)"
        os.makedirs(os.path.join(PAYLOAD_STORE, "e2e"), exist_ok=True)
        ref = f"e2e/{RUN}.pdf"
        with open(os.path.join(PAYLOAD_STORE, ref), "wb") as f:
            f.write(pdf)
        mid = f"out-mp-{RUN}"
        publish_outbound(mid, "TestUnsignedNoAck", [{"contentType": "application/pdf", "ref": ref}])
        got = wait_for(lambda: next(((ct, raw) for ct, raw in raw_requests
                                     if ct.startswith("multipart/related") and mid.encode() in raw), None))
        if not got:
            return False, f"partner kreeg geen multipart; status={status(mid, 'OUTBOUND')}"
        parts = split_parts(*got)
        same = len(parts) == 1 and parts[0][1] == pdf
        return same and wait_for(lambda: status(mid, "OUTBOUND") in ("SENT", "DELIVERED")), \
            f"bijlagen={len(parts)} identiek={same} status={status(mid, 'OUTBOUND')}"
    check("uitgaand bericht met PDF komt als multipart met identieke bytes bij de partner", outbound_multipart)

    print("\nOutbound + ACK-controles")
    n = len(received)
    mo_be = f"out-be-{RUN}"

    def out_be():
        publish_outbound(mo_be, "TestUnsignedNoAck")
        got = wait_for(lambda: partner_got(mo_be))
        return bool(got) and wait_for(lambda: status(mo_be, "OUTBOUND") in ("SENT", "DELIVERED")), \
            f"status={status(mo_be, 'OUTBOUND')}"
    check("BE-bericht bij de partner afgeleverd", out_be)

    mo = f"out-rm-{RUN}"

    def out_rm():
        publish_outbound(mo, "TestUnsignedWithAck")
        return bool(wait_for(lambda: partner_got(mo) and status(mo, "OUTBOUND") == "SENT")), \
            f"status={status(mo, 'OUTBOUND')}"
    check("RM-bericht bij de partner, status SENT (wacht op ACK)", out_rm)
    check("RM-bericht vraagt om een ACK (eb:AckRequested)",
          lambda: (any(mo in b and "AckRequested" in b for b in received), "geen AckRequested"))

    def still_sent(xml, oin, label):
        post(xml, oin=oin)
        time.sleep(1.5)
        return status(mo, "OUTBOUND") == "SENT", f"{label}: status={status(mo, 'OUTBOUND')}"
    check("ACK met gespoofde mTLS-OIN wordt genegeerd",
          lambda: still_sent(ack_xml(mo), STRANGER, "spoof"))
    check("ACK zonder OIN-header wordt genegeerd", lambda: still_sent(ack_xml(mo), None, "geen header"))
    check("ACK van een partij buiten de CPA wordt genegeerd",
          lambda: still_sent(ack_xml(mo, frm=STRANGER), STRANGER, "vreemde partij"))
    check("ACK onder een onbekende CPA wordt genegeerd",
          lambda: still_sent(ack_xml(mo, cpa="urn:onbekend"), PARTNER, "andere CPA"))

    def good_ack():
        post(ack_xml(mo))
        return bool(wait_for(lambda: status(mo, "OUTBOUND") == "DELIVERED")), \
            f"status={status(mo, 'OUTBOUND')}"
    check("geldige ACK van de ontvanger -> DELIVERED", good_ack)

    mo_err = f"out-err-{RUN}"
    publish_outbound(mo_err, "TestUnsignedWithAck")
    wait_for(lambda: status(mo_err, "OUTBOUND") == "SENT")
    post(message_error_xml(mo_err, frm=STRANGER), oin=STRANGER)
    time.sleep(1.5)
    check("MessageError van een vreemde partij laat het bericht ongemoeid",
          lambda: (status(mo_err, "OUTBOUND") == "SENT", f"status={status(mo_err, 'OUTBOUND')}"))
    post(message_error_xml(mo_err))
    check("MessageError van de ontvanger -> FAILED",
          lambda: (bool(wait_for(lambda: status(mo_err, "OUTBOUND") == "FAILED")),
                   f"status={status(mo_err, 'OUTBOUND')}"))

    print("\nCPA-status")
    h = {"Content-Type": "application/json"}
    http("PATCH", f"{CPA}/api/cpa/{CPA_ID}/status", '{"status":"SUSPENDED"}', h)
    mo_susp, mi_susp = f"out-susp-{RUN}", f"in-susp-{RUN}"
    try:
        publish_outbound(mo_susp, "TestUnsignedNoAck")
        check("verzenden onder geschorste CPA -> FAILED (CPA_NOT_ACTIVE), niets verzonden", lambda: (
            bool(wait_for(lambda: status(mo_susp, "OUTBOUND") == "FAILED"))
            and "CPA_NOT_ACTIVE" in (message(mo_susp, "OUTBOUND") or {}).get("errorMessage", "")
            and not partner_got(mo_susp), f"{message(mo_susp, 'OUTBOUND')}"))
        check("inkomend bericht onder geschorste CPA wordt geweigerd", lambda: (
            post(business(mi_susp, "TestUnsignedNoAck"))[0] >= 0 and status(mi_susp, "INBOUND") != "DELIVERED",
            f"status={status(mi_susp, 'INBOUND')}"))
    finally:
        http("PATCH", f"{CPA}/api/cpa/{CPA_ID}/status", '{"status":"ACTIVE"}', h)

    failed = [r for r in results if not r[1]]
    print(f"\n{len(results) - len(failed)}/{len(results)} geslaagd")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
