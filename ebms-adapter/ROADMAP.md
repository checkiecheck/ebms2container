# Roadmap en backlog – Digikoppeling ebMS2 Adapter

Eén overzicht van wat er is, wat er loopt en wat nog open staat. De historie per wijziging (oorzaken,
tests, keuzes) staat in [`../memory/PRD.md`](../memory/PRD.md); dit document is het actuele overzicht.

Bijgewerkt: 10 december 2026.

**Legenda:** ✅ gereed · 🔶 deels · ⏳ open · 💬 voorgesteld, wacht op keuze · ⚠️ aandachtspunt · ⛔ bewust afgewezen

> Items met "te verifiëren" zijn niet opnieuw in de code gecontroleerd en komen uit het PRD.

---

## 1. Gerealiseerd (samenvatting)

| Gebied | Status | Inhoud |
|---|---|---|
| Basis (fase 1–5) | ✅ | Maven multi-module, ebXML-modellen, CXF SOAP-endpoint, CPA-REST, XML-DSig/XML-Enc, KeyStore, Reliable Messaging, E2E-pipeline, Helm |
| Release 1.0 / 1.1 | ✅ | Go-live scope, dynamische mTLS, anti-spoofing, watchdog |
| CPA-beheer | ✅ | PUT/PATCH, partij-, certificaat- en kanaalsynchronisatie uit XML, afleverkanalen in de UI |
| Reliable Messaging | ✅ | Asynchrone ACK's, duplicaatonderdrukking, `syncReplyMode` uit de CPA |
| Inbound-routering per service | ✅ | Queue `ebms.inbound.svc.<service>` met eigen DLQ, CanReceive-validatie, publisher-confirm |
| Bijlagen (multipart) | ✅ | Versturen en ontvangen via payload-store, manifest-controle, tabel `ebms_attachment` (V8) |
| Upload/download-API | ✅ | `POST /api/payloads` en `GET /api/payloads?ref=`, binair en gestreamd, SHA-256 en grootte onderweg bepaald |
| Ondertekende bijlagen (uitgaand) | ✅ | `cid:`-reference met vooraf berekende digest in dezelfde handtekening; crypto-service krijgt nooit de bytes |
| Bestandsnamen | ✅ | `file_name` (V9) uit BO, `Content-Disposition` of `<bestandsnaam>`; admin-endpoint en UI-sectie |
| Ping (connectiviteit) | 🔶 | `fromPartyId` wordt server-side gevalideerd (eigen identiteit), Pong via `RefToMessageId` en configureerbare timeout. Rest: zie 3 |
| Outbound messageId | ✅ | Terugval op `header.messageInfo.messageId`; niet-herstelbare fouten gaan naar de DLQ |

---

## 2. Beheer-UI (admin-dashboard)

Wat de UI nu laat zien: berichtenlijst (filters Alle/Inbound/Outbound/Failed, zoeken, sorteren,
automatisch verversen, nieuwste 100), per bericht service/action, bijlagen (naam) en foutreden in de lijst,
details met raw SOAP en bijlagen, CPA-beheer, eigen identiteit en connectiviteitsping.

| # | Item | Status | Opmerking |
|---|---|---|---|
| U1 | Service en action in de berichtenlijst | ✅ | Eigen kolom; ook doorzoekbaar |
| U2 | Bijlage-indicatie en zoeken op bestandsnaam | ✅ | Kolom Bijlagen (📎, eerste naam, aantal); `attachmentCount` en `attachmentFileNames` in de lijst-API, per pagina in één query |
| U3 | Foutreden in de lijst | ✅ | Ingekorte reden onder de status, volledig bij hover en in de details |
| U4 | Server-side filter op `conversationId` (P1, geparkeerd) | ⏳ | Bewust uitgesteld tot de orchestrator-proxy (U9). Zoeken werkt nu alleen op de eerste geladen 100. Gepagineerde query op index `conversation_id` |
| U5 | Filters op status, datum en `conversationId` server-side | ⏳ | Uitgesteld samen met U4 en U9 |
| U6 | `duplicateCount`, `targetQueue` tonen; statusfilters DELIVERED/SENT/PROCESSED/DUPLICATE | 💬 | Velden zitten al in de API |
| U7 | Doorklikken door de berichtketen (`refToMessageId`) | 💬 | |
| U8 | Opnieuw verzenden en inzicht in de DLQ | 💬 | Vraagt een ontwerpkeuze (zelfde `messageId`, idempotentie) en backend-werk |
| U9 | CPA-API's vanuit de UI via de orchestrator laten lopen | ⏳ | Eerder genoemd ("later"). Hier hangen de server-side filters (U4, U5) aan |
| U10 | Oude velden `payloadRef` en `payloadContentType` in de details | 💬 | Horen bij het oude single-payloadformaat; bijlagen zijn leidend |
| U11 | Status uit het CPA-XML (`proposed`) niet meer tonen in de CPA-kaart | ✅ | Verwarrend naast de adapter-status; die bepaalt het verkeer. De upload-mapping (XML-status naar startwaarde) is ongewijzigd |

---

## 3. Berichtafhandeling en protocol

| # | Item | Status | Opmerking |
|---|---|---|---|
| B1 | Inkomende ondertekende berichten met bijlage | ⏳ | Worden nu afgewezen (`NotSupported`). `verify` moet de `cid:`-references met opgeslagen bytes kunnen oplossen; ACK met `ds:Reference` nog te bouwen |
| B2 | Bijlagen bij versleutelde profielen (uitgaand en inkomend) | ⏳ | Uitgaand geweigerd met `ATTACHMENTS_NOT_SUPPORTED` |
| B3 | ACK-signing (`AckRequested signed=true`) | ⏳ | Bewust buiten scope gehouden |
| B4 | Foutcode voor een onoplosbare `cid` (nu `MimeProblem`), `start`/`type`-parameters | ⏳ | Te verifiëren in de OASIS ebMS 2.0-spec |
| B5 | Pong volledig correleren (CPA, conversation, omgedraaide From/To) | ⏳ | Nu alleen `RefToMessageId` |
| B6 | Ping alleen voor actieve, niet-verlopen CPA | ⏳ | Te verifiëren |
| B7 | mTLS-certificaatkeuze scheiden van signing/encryptie-certificaten | ⏳ | |
| B8 | SSRF-beperking voor CPA-endpoints (loopback, link-local, metadata) | ⏳ | |
| B9 | Aparte korte ping-timeouts, audit/metrics, echte partner-HTTP-status | 🔶 | Timeout is configureerbaar (`ebms.ping.async-pong-timeout-ms`) |
| B10 | Kanaalkeuze bij meerdere hosts per partner (waarschuwing of verplichte `channelId`) | ⏳ | Nu eerste kanaal |
| B11 | Crashvenster tussen RabbitMQ-publicatie en `DELIVERED` | ⏳ | Consumers moeten idempotent zijn op `messageId` |
| B12 | MTOM-bijlagen | ⏳ | Ondersteund is SOAP with Attachments (multipart/related), geen MTOM |
| B13 | WSDL-generatie voor het SOAP-endpoint | ⏳ | |

---

## 4. Opslag van bijlagen (payload-store)

Besluit: de store is nog niet uitgekristalliseerd. `PayloadStore` is een interface; een andere variant
(blob, S3) wordt later een aparte implementatie, zodat de klant kan kiezen. De `ref` blijft ondoorzichtig.

| # | Item | Status | Opmerking |
|---|---|---|---|
| S1 | Bestandssysteem-store (huidig) | ✅ | Standaard `${java.io.tmpdir}/ebms-payloads`. Bestanden zijn weg bij het opnieuw aanmaken van de pod (voor de POC acceptabel) |
| S2 | Orchestrator met één replica draaien | ⚠️ | Chart staat op 2 (HPA 2–5); een upload op pod A is niet leesbaar voor pod B. Chart bewust niet aangepast |
| S3 | Blob/S3-implementatie van `PayloadStore` | ⏳ | Moet streamen (`store`/`open`); contenttype als objectmetadata |
| S4 | Opschoning en bewaartermijn van uploads en ontvangen bijlagen | ⏳ | Nu geen delete of retention |
| S5 | Download-header `Content-Disposition` met bestandsnaam | ⏳ | Dashboard gebruikt het `download`-attribuut |
| S6 | Streamen bij verzenden (nu volledig in geheugen, max 25 MB) | ⏳ | Nodig voor grotere bestanden |
| S7 | Authenticatie op `/api/payloads` | ⏳ | Valt onder ingress (zie 5) |

---

## 5. Beveiliging en productie

| # | Item | Status | Opmerking |
|---|---|---|---|
| P1 | Authenticatie en autorisatie voor `/admin`, `/api/admin`, `/api/cpa`, `/api/payloads` op ingressniveau | ⏳ | Architectuurkeuze: niet in de orchestrator zelf |
| P2 | Ingress-proxy met mTLS-offloading, `X-Forwarded-Client-OIN` uit het clientcertificaat | ⏳ | Fase 5 |
| P3 | Kubernetes NetworkPolicies (crypto-service, CPA-service, PostgreSQL, RabbitMQ) | ⏳ | |
| P4 | Productiesecrets uit defaults en voorbeelden; alleen Vault/Kubernetes Secrets; placeholders blokkeren in CI | ⏳ | |
| P5 | Actuator-details en environment/info beperken tot interne probes | ⏳ | |
| P6 | Prometheus/Grafana-dashboards | ⏳ | |
| P7 | Auditor: consumer voor `ebms.audit.events` | ⏳ | Voorkeur: gestructureerde JSON-auditregel naar ELK; losse service blijft een optie |

---

## 6. CPA- en certificaatvernieuwing

Uitgangspunt: een vernieuwing betekent oud en nieuw CPA tijdelijk naast elkaar registreren. De BO stapt dus
altijd zelf over op de nieuwe `cpaId`; de adapter kiest nooit automatisch een CPA (anders is niet meer
duidelijk onder welke overeenkomst een bericht is verstuurd). Twee actieve CPA's met dezelfde services
botsen niet: alles is uniek per `cpa_id` en de inbound-queue is per service.

| # | Item | Status | Opmerking |
|---|---|---|---|
| C1 | Ondertekenen met de sleutel die bij het eigen certificaat in de CPA hoort | ⏳ | Nu één vaste alias (`ebms.outbound.signing-key-alias`), ook voor onze ACK's. Zelfde matching als mTLS (`OutboundSslContextFactory.selectAlias`): eigen certificaten uit de CPA (gebruik `SIGNING`/`SIGNING_ENCRYPTION`, anders alle) naar alias. De orchestrator stuurt de publieke certificaten mee; de crypto-service kiest de alias, de sleutels blijven daar. Terugval op de vaste alias met waarschuwing. Matching-code in `ebms-common` |
| C2 | Optie `ebms.outbound.signing-strict` | ⏳ | Aan: geen match betekent niet verzenden, in plaats van stil met de verkeerde sleutel ondertekenen. Standaard uit |
| C3 | Status `DRAINING` voor de oude CPA | ⏳ | Alleen nog ACK's en signalen voor bestaande berichten, geen nieuw uitgaand verkeer. Nu is suspenderen een harde stop: ACK's onder de oude CPA worden genegeerd en berichten blijven `SENT` |
| C4 | Keystore van de crypto-service herladen zonder herstart | ⏳ | Wordt nu alleen bij het opstarten geladen. De orchestrator pikt wijzigingen wel zelf op (mTLS-cache en identiteit). Beide keystores moeten dezelfde sleutels bevatten |
| C5 | Waarschuwing bij een bijna verlopen eigen certificaat | ⏳ | Bijvoorbeeld 30 dagen vooraf, in UI en log. `notAfter` is al bekend in `/api/admin/identity` |
| C6 | Geldigheidsdatums van de CPA (begin/eind) afdwingen | ⏳ | Worden nu opgeslagen, bij verkeer niet gecontroleerd; alleen een logwaarschuwing bij laden. Beslissen of dit gewenst is |
| C7 | Partnercertificaat vernieuwen | ✅ | De verificatie probeert alle geldige certificaten van de afzender binnen één CPA; een tweede CPA is hiervoor niet nodig |
| C8 | Beheer-draaiboek | ⏳ | Certificaat in beide keystores, crypto-service herladen, nieuwe CPA laden, BO schakelt over, wachten op alle ACK's, oude CPA suspenderen |

Buiten scope (bewust): encryptie en decryptie (`-e`-profielen). Ter info voor later: uitgaand versleutelen gebruikt de
partij-OIN als keystore-alias (`recipientAlias = toPartyId`) in plaats van het certificaat uit de CPA, waardoor een
partnercertificaat niet voor twee CPA's tegelijk kan verschillen; bij ontsleutelen hoort de sleutelkeuze bij de
`EncryptedKey` in het bericht en niet bij de CPA.

---

## 7. Bewust afgewezen (voor de volledigheid)

| Item | Reden |
|---|---|
| URL-mapping (CPA-endpoint-override voor Logius-certificering) | "Niet nodig, alles onder controle met hosts en certs" |
| Helm: keystore als Secret-volume in plaats van lege PVC | "Niet nodig, deploy is geregeld" |
| Duplicaat-metriek (Micrometer) | Afgewezen in september 2026 |

---

## Faseoverzicht (afgeleid van het PRD)

| Fase | Inhoud | Status |
|---|---|---|
| 1–5 | Structuur, modellen, SOAP/CPA, XML-DSig/Enc, Reliable Messaging, E2E, Helm | ✅ |
| Release 1.0 / 1.1 | Go-live, mTLS, anti-spoofing, watchdog | ✅ |
| Bijlagen en payload-API | Multipart, upload/download, ondertekend uitgaand, bestandsnamen | ✅ (inkomend ondertekend: B1) |
| Beheer-UI vervolg | U1–U3 en U11 gereed; U4/U5 wachten op de proxy (U9); U6–U8, U10 open | 🔶 |
| Certificaat- en CPA-vernieuwing | Sectie 6 (C1–C8) | ⏳ |
| Productie-klaar | Secties 4 en 5 | ⏳ |
