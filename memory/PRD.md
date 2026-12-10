# PRD – Digikoppeling ebMS2 Adapter

## Probleemstelling
Vervangen van een verouderde monolithische Digikoppeling ebMS2 codebase door een
schaalbare, container-native microservices-architectuur op basis van Zero-Trust.

## Doelstelling
Bouwen van een moderne ebMS2 adapter conform:
- Digikoppeling Koppelvlakstandaard ebMS2 **v3.3.2**
- **ISO 15000** / OASIS ebXML Messaging Services v2.0

---

## Architectuur

### Services
| Service             | Poort | Technologie                         | Database              |
|---------------------|-------|-------------------------------------|-----------------------|
| ebms-orchestrator   | 8080  | Spring Boot 3.4 + Apache CXF 4      | postgres-orch  :5433  |
| cpa-service         | 8081  | Spring Boot 3.4 + Caffeine cache    | postgres-cpa   :5434  |
| crypto-service      | 8082  | Spring Boot 3.4 + Santuario + BC    | postgres-crypto :5435 |
| RabbitMQ            | 5672  | RabbitMQ 3.13                       | –                     |

### Tech Stack
- **Java:** 21 LTS (Eclipse Temurin)
- **Framework:** Spring Boot 3.4.1
- **SOAP:** Apache CXF 4.0.4
- **XML Security:** Apache Santuario 3.0.4
- **PKI:** Bouncy Castle 1.78.1
- **Database:** PostgreSQL 16 + Spring Data JPA
- **Migraties:** Flyway 10.x
- **Messaging:** Spring AMQP + RabbitMQ 3.13
- **Build:** Maven 3.9 (multi-module)
- **Code-generatie:** Lombok 1.18.36 + MapStruct 1.6.3

---

## Gebruikerskeuzes
- Build tool: **Maven**
- Message Broker: **RabbitMQ**
- DB-migraties: **Flyway**
- Projectlocatie: `/app/ebms-adapter/`

---

## Wat is geïmplementeerd

### Fase 1 (voltooid – februari 2026)
- [x] Maven multi-module parent POM (`ebms-parent 1.0.0-SNAPSHOT`)
- [x] Module POMs: ebms-common, ebms-orchestrator, cpa-service, crypto-service
- [x] `RabbitMqConfig.java` – AMQP exchange + 4 queues (incl. DLQ)
- [x] `application.yml` voor elk service (extern configureerbaar via env vars)
- [x] Flyway migratie V1 voor alle drie databases
- [x] Multi-stage Dockerfiles voor alle drie services
- [x] `docker-compose.yml` met 3x PostgreSQL + RabbitMQ + 3 services

### Fase 2 (voltooid – februari 2026)

#### ebms-common – Gedeelde domeinmodellen
- [x] `model/ebxml/EbxmlProfile.java` – 6 Digikoppeling-profielen enum
- [x] `model/ebxml/PartyId.java` – ebXML PartyId DTO
- [x] `model/ebxml/MessageInfo.java` – ebXML MessageInfo DTO
- [x] `model/ebxml/ServiceType.java` – ebXML Service DTO
- [x] `model/ebxml/AckRequested.java` – ebXML AckRequested DTO
- [x] `model/ebxml/EbxmlMessageHeader.java` – volledig ebXML MessageHeader DTO
- [x] `model/cpa/CpaDto.java` – CPA data transfer object
- [x] `model/cpa/PartyInfoDto.java` – partij-informatie DTO
- [x] `model/cpa/DeliveryChannelDto.java` – afleverkanaal DTO
- [x] `model/amqp/EbmsInboundMessage.java` – AMQP inbound message model
- [x] `model/amqp/EbmsOutboundMessage.java` – AMQP outbound message model
- [x] `model/amqp/AuditEvent.java` – AMQP audit event model
- [x] `util/OinValidator.java` – OIN-validatie (ISO 6523)
- [x] `exception/EbmsException.java` + CpaNotFoundException + DuplicateMessageException + XmlSecurityException

#### cpa-service – CPA REST API
- [x] JPA-entities: CpaEntity, CpaPartyEntity, PartnerCertificateEntity
- [x] Repositories: CpaRepository, CpaPartyRepository, PartnerCertificateRepository
- [x] `CpaMapper.java` – MapStruct mapper
- [x] `CpaService.java` – businesslogica met Caffeine caching
- [x] `CpaController.java` – REST CRUD + partijen + certificaten endpoints
- [x] `CpaErrorHandler.java` – RFC 9457 ProblemDetail responses

#### ebms-orchestrator – SOAP Endpoint + Reliable Messaging
- [x] JPA-entities: EbmsMessageEntity, MessageStatus (enum), MessageDirection (enum)
- [x] `EbmsMessageRepository.java` – incl. queries voor retry en expiry
- [x] `OrchestratorService.java` – bericht-lifecycle, duplicate check, AMQP-publish
- [x] `SoapHelper.java` – SOAP-parser + ACK/Pong/Error factory-methoden
- [x] `EbmsMessageProvider.java` – JAX-WS Provider<SOAPMessage> CXF endpoint
- [x] `PingEchoService.java` – Ping/Pong (ISO 15000-2)
- [x] `CxfEndpointConfig.java` – CXF bus-registratie

#### crypto-service – XML-DSig (RSA-SHA256 / ECDSA-SHA256)
- [x] JPA-entities: KeyPairMetadataEntity, CryptoAuditLogEntity
- [x] Repositories: KeyPairMetadataRepository, CryptoAuditLogRepository
- [x] `KeyStoreService.java` – PKCS12 KeyStore management (Bouncy Castle)
- [x] `XmlSigningService.java` – XML-DSig sign + verify + C14N (Apache Santuario)
- [x] `CryptoController.java` – REST API voor sign/verify/keys
- [x] DTOs: SignRequest, SignResponse, VerifyRequest, VerifyResponse

### Fase 3 (voltooid – februari 2026)

#### XML-Enc Encryptie (crypto-service)
- [x] `XmlEncryptionService.java` – AES-256-GCM encryptie + RSA-OAEP sleutelinkapseling
- [x] `EncryptRequest.java` / `EncryptResponse.java` – request/response DTOs
- [x] `DecryptRequest.java` / `DecryptResponse.java` – request/response DTOs
- [x] `CryptoController` uitgebreid: `POST /api/crypto/encrypt` + `POST /api/crypto/decrypt`

#### CPA-Validatie in Orchestrator
- [x] `CpaValidationService.java` – HTTP-aanroep naar cpa-service (CPA status + OIN check)
- [x] `CpaValidationResult.java` – resultaat-klasse (success/failure/serviceUnavailable)
- [x] `RestClientConfig.java` – Spring RestClient geconfigureerd voor cpa-service
- [x] `OrchestratorService` bijgewerkt: CPA-validatie vóór berichtverwerking (fail-closed)

#### Reliable Messaging Retry-Scheduler
- [x] `RetryProperties.java` – configuratie-properties (max-retries, retry-interval-seconds, etc.)
- [x] `OrchestratorService.retryFailedMessages()` – `@Scheduled` retry-scheduler
- [x] `application.yml` bijgewerkt: `retry-check-interval-ms: 300000`

#### Testcontainers Integratietests (uitgebreid – februari 2026)
- [x] `InboundPipelineIntegrationTest.java` – 9 testscenario's inbound pipeline (zie Fase 5)
- [x] `OutboundPipelineIntegrationTest.java` – 10 testscenario's outbound pipeline:
  - osb-be (Best Effort): geen crypto, status DELIVERED
  - osb-rm (Reliable Messaging): geen crypto, status SENT, isAckRequested=true
  - osb-be-s (signing only): sign aangeroepen, DELIVERED
  - osb-rm-s (signing + RM): sign aangeroepen, SENT
  - osb-rm-e (sign + encrypt): InOrder sign→encrypt, verstuurde XML='ENCRYPTED:SIGNED:...', SENT
  - Foutpad: null header → nack(requeue=false) → DLQ, geen DB-opslag
  - Retry: EbmsException eerste poging → requeue → tweede poging DELIVERED (upsert-idempotentie)
  - Audit-event: MESSAGE_SENT op ebms.audit.events
  - Payload-metadata: payloadRef/payloadContentType correct gepersisteerd
  - Throughput: 5 opeenvolgende berichten allemaal DELIVERED
- [x] Awaitility toegevoegd aan ebms-orchestrator pom.xml (scope=test, versie via Spring Boot BOM)

#### Bug-fix (februari 2026)
- [x] `OutboundMessageService.persistOutboundMessage()` – idempotente upsert toegevoegd:
  `findByMessageId().map(UPDATE).orElseGet(INSERT)` — lost unique-constraint fout op bij RabbitMQ retry (nack + requeue)

#### Code-kwaliteitsfix (februari 2026)
- [x] `CpaValidationService.java` – ontbrekende klasse-sluitaccolade `}` toegevoegd (EOF)
- [x] `OrchestratorService.java` – ontbrekende `import nl.logius.ebms.common.model.amqp.EbmsAckEvent` toegevoegd; FQN-gebruik vervangen door korte klassenaam
- [x] `cpa-service/application.yml` – `channel-by-party` toegevoegd aan `spring.cache.cache-names`
- [x] `ebms-orchestrator/application.yml` – `cache-names: [outbound-channel]` sectie toegevoegd
- [x] Alle 3 Dockerfiles – ENTRYPOINT in correcte exec-form (geen shell-variabele interpolatie)

#### Build-stabilisatie (februari 2026)
- [x] CXF upgrade: `4.0.4` → `4.1.8` – Spring Boot 3.4 / Spring 6.2 aligned; lost JAXB-ContextFactory hard-ref op + httpclient5 versieconflict
- [x] Santuario upgrade: `3.0.4` → `3.0.6` – bevat Java-21 module-toegang bug-fixes
- [x] Expliciete versie-pinning toegevoegd aan `dependencyManagement`: `httpclient5:5.4.1`, `woodstox-core:7.1.1`, `jakarta.activation-api:2.1.3`
- [x] `dependencyConvergence` enforcer-regel toegevoegd – faalt de build bij divergente transitive versies i.p.v. stille runtime crashes
- [x] `lombok-mapstruct-binding:0.2.0` toegevoegd als annotation-processor – garandeert correcte Lombok→MapStruct verwerkingsvolgorde op Java 21
- [x] Surefire `argLine` verbeterd: `@{argLine}` prefix (JaCoCo-compatibel) + extra `--add-opens` voor Santuario/Xerces/Bouncy Castle
- [x] `.mvn/jvm.config` aangemaakt – JVM-flags actief bij elke lokale `mvn`-aanroep
- [x] `.mvn/maven.config` aangemaakt – `--no-transfer-progress --batch-mode` voor alle builds
- [x] `.mvn/wrapper/maven-wrapper.properties` aangemaakt – pinned op Maven 3.9.9
- [x] Alle 3 Dockerfiles: `COPY .mvn .mvn` toegevoegd zodat config ook in Docker-build actief is


  - osb-be (plaintext): geen crypto, persistentie en AMQP-publish geverifieerd
  - osb-be-s (signed): `CryptoServiceClient.verify()` aangeroepen, decrypt NIET
  - osb-be-e (encrypted): `CryptoServiceClient.decrypt()` aangeroepen, ontsleutelde SOAP opgeslagen
  - osb-rm-e (encrypted + signed): decrypt → verify volgorde gegarandeerd via `InOrder`
  - Foutpad: ongeldige handtekening → `XmlSecurityException`, geen DB-opslag
  - Foutpad: dubbele messageId → `DuplicateMessageException`
  - Foutpad: CPA-validatie geblokkeerd → `EbmsException`, geen crypto-aanroepen
  - ACK-verwerking: SENT→DELIVERED status + `EbmsAckEvent` op `ebms.ack.events`
  - Audit: `AuditEvent` `MESSAGE_RECEIVED` gepubliceerd op `ebms.audit.events`



---

### Fase 4 (voltooid – februari 2026)

#### CryptoServiceClient – Zero-Trust HTTP-facade (ebms-orchestrator)
- [x] `CryptoServiceClient.java` – sign(), verify(), encrypt(), decrypt() via RestClient
- [x] `cryptoRestClient` @Bean toegevoegd aan `RestClientConfig`
- [x] HTTP 4xx/5xx vertaald naar `XmlSecurityException`
- [x] 4 crypto-DTO's verplaatst naar `ebms-common`: `SignResponse`, `VerifyResponse`, `EncryptResponse`, `DecryptResponse`

#### OutboundSoapClient – CXF Dispatch SOAP-client (ebms-orchestrator)
- [x] `OutboundSoapClient.java` – CXF `Dispatch<SOAPMessage>` Message mode, geen WSDL
- [x] Configureerbare timeouts via CXF `HTTPConduit` (`HTTPClientPolicy`)
- [x] Optionele mTLS `SSLContext` injectie (PKIoverheid-certificaten)
- [x] SOAP Fault detectie → `EbmsException`

#### OutboundMessageService – Asynchrone AMQP pipeline (ebms-orchestrator)
- [x] `OutboundMessageService.java` – `@RabbitListener(QUEUE_OUTBOUND)` met manual ack
- [x] `CpaChannelCacheService.java` – aparte `@Service` voor `@Cacheable` CPA-kanaal lookup (AOP proxy-fix)
- [x] Pipeline: CPA-lookup → signing → encryptie → verzenden → status-bijwerken
- [x] Status-machine: Best Effort → `DELIVERED`, Reliable Messaging → `SENT`
- [x] `RabbitMqConfig` uitgebreid met `SimpleRabbitListenerContainerFactory` (manual ack mode)
- [x] Caffeine cache geconfigureerd (`spring.cache.caffeine.spec`)

#### ACK-verwerking – Reliable Messaging completering (ebms-orchestrator)
- [x] `SoapHelper.isAcknowledgment()` + `parseRefToMessageId()` – ACK-detectie in SOAP header
- [x] `SoapHelper.buildOutboundSoap()` – SOAP-envelop opbouwen vanuit `EbxmlMessageHeader`
- [x] `OrchestratorService.handleAcknowledgment()` – status `SENT` → `DELIVERED` via `RefToMessageId`
- [x] `EbmsMessageProvider` – ACK-routering vóór normale berichtverwerking

#### cpa-service uitbreiding
- [x] `CpaDeliveryChannelEntity.java` + `CpaDeliveryChannelRepository.java`
- [x] `CpaService.findDeliveryChannel()`, `findDeliveryChannels()`, `addDeliveryChannel()`
- [x] `CpaController`: `GET /api/cpa/{cpaId}/channels`, `GET /api/cpa/{cpaId}/channels/{partyId}`, `POST /api/cpa/{cpaId}/channels`
- [x] `CpaMapper.toChannelDto()` + `toChannelDtoList()`

#### Flyway + DB
- [x] `V2__add_sent_status.sql` – PostgreSQL ENUM uitgebreid met `SENT`
- [x] `MessageStatus.SENT` toegevoegd aan Java enum

### Fase 5 – E2E Inbound Pipeline + ACK Notificatie + Helm (voltooid – februari 2026)

#### ebms-orchestrator – Inbound crypto pipeline
- [x] `OrchestratorService.processInboundMessage()` uitgebreid:
  - Stap 2: Inbound XML-Enc decryptie via `CryptoServiceClient.decrypt()` (enkel bij versleuteld bericht)
  - Stap 3: Inbound XML-DSig verificatie via `CryptoServiceClient.verify()` (enkel bij ondertekend bericht)
  - `processedSoap` string consistent doorgegeven aan verify, entity opslag en AMQP-publish
  - `@Value("${ebms.inbound.decryption-key-alias:encryption-key}")` voor configureerbaar decryptie-alias
- [x] `OrchestratorService.handleAcknowledgment()` uitgebreid:
  - Publiceert `EbmsAckEvent` op `ebms.ack.events` queue na SENT→DELIVERED status-update
  - `ackSenderPartyId` gevuld met `entity.getToPartyId()` (de partij die de ACK stuurde)
  - Try/catch zodat mislukte AMQP-publish de transactie niet blokkeert
- [x] `SoapHelper.java` uitgebreid:
  - `hasSignature()` – detecteert XML-DSig `ds:Signature` in header én body
  - `hasEncryptedBody()` – detecteert XML-Enc `xenc:EncryptedData` in body
  - `isAcknowledgment()` – detecteert ebMS2 `Acknowledgment` in SOAP-header
  - `parseRefToMessageId()` – parseert `RefToMessageId` uit inkomende ACK
  - `buildOutboundSoap()` – construeert volledige SOAP 1.1 envelop met ebXML MessageHeader
  - `SOAP-ENV:actor` namespace correct op `AckRequested` element (SOAP 1.1 conformant)

#### ebms-common – Nieuw AMQP event
- [x] `EbmsAckEvent.java` – backoffice notificatie-event voor definitieve bevestiging rm-berichten

#### Helm umbrella chart (`/app/ebms-adapter/helm/`)
- [x] `Chart.yaml` – umbrella chart met bitnami/postgresql en bitnami/rabbitmq dependencies
- [x] `values.yaml` – globale values voor alle subcharts (Kong Ingress, resources, autoscaling, secrets)
- [x] Subcharts: `ebms-orchestrator`, `cpa-service`, `crypto-service`
  - Deployment, Service, ConfigMap, Secret, HPA, ServiceAccount templates
  - `ebms-orchestrator` ingress: Kong Ingress Controller annotaties (protocols, strip-path, plugins)
  - `KongPlugin` rate-limiting resource (100 req/min) binnen `ingress.enabled` guard
  - `crypto-service`: PVC voor PKIoverheid keystore
- [x] `postgresql-initdb-configmap.yaml` – aanmaken van 3 databases bij PostgreSQL initialisatie

---


### Release 1.0 MVP – Go-Live scope (voltooid – augustus 2026)

Scope-akkoord met gebruiker: alleen Task 1 (outbound mTLS) + Task 2 (message monitoring UI).
Reliable Messaging Acks, keystore-rotatie en zware audit-logging expliciet uitgesteld.

#### Task 1 – Outbound mTLS Client (ebms-orchestrator)
- [x] `soap/EbmsOutboundSSLProperties.java` – `@ConfigurationProperties(prefix="ebms.outbound.ssl")`:
  keystore-path, keystore-password, truststore-path, truststore-password (env: KEYSTORE_PATH,
  KEYSTORE_PASSWORD, TRUSTSTORE_PATH, TRUSTSTORE_PASSWORD)
- [x] `soap/OutboundSoapClient.java` – constructor injecteert `EbmsOutboundSSLProperties` i.p.v.
  losse `SSLContext`-bean; bouwt SSLContext via Apache HttpClient 5
  `org.apache.hc.core5.ssl.SSLContexts.custom().loadKeyMaterial()/.loadTrustMaterial()`
  - Graceful fallback: ontbrekende/lege keystore-config → warning-log + plain HTTP/HTTPS
  - Bestaande CXF `HTTPConduit`/`TLSClientParameters`-injectie in `configureMtls()` ongewijzigd
- [x] `pom.xml` – `httpclient5` dependency toegevoegd (versie via parent-BOM 5.4.1, geen conflict)
- [x] `application.yml` – `ebms.outbound.ssl.*` block met env-var placeholders

#### Task 2 – Basic Message Monitoring REST API + Admin UI
- [x] `controller/MessageController.java` – `GET /api/admin/messages?page=&size=` (default size 50,
  sort timestamp DESC), retourneert `Page<MessageDto>` via `EbmsMessageRepository.findAll(Pageable)`
- [x] `dto/MessageDto.java` – read-only record (geen raw JPA-entity serialisatie)
- [x] `static/admin/index.html` – vanilla JS + Tailwind CDN dashboard, bereikbaar op
  `/admin/index.html`; tabel laatste 50 berichten, statuskleuren (groen/amber/rood/blauw),
  details-modal met volledige payload-metadata + raw SOAP XML, auto-refresh 10s, paginering

**Let op:** kon niet lokaal compileren/testen — deze sandbox heeft geen JDK/Maven geïnstalleerd
(alleen bedoeld voor het voorbereiden van bestanden; build/deploy gebeurt via `deploy.sh` door de
gebruiker). Code is grondig handmatig gereviewd op imports, method-signatures en package-conventies
conform bestaande stijl (RestClientConfig, RetryProperties patterns).

#### Task 2 uitbreiding – CPA Beheer tab (voltooid – augustus 2026)
- [x] `static/admin/index.html` – tab-navigatie toegevoegd (Berichten / CPA Beheer), single file
- [x] Drag-and-drop CPA XML upload-zone + bestaande-CPA zoekfunctie (`GET /api/cpa/{cpaId}`)
- [x] Browser-side `DOMParser` parsing (namespace-agnostisch: `getElementsByTagNameNS('*', ...)`)
  van cpaid, Status, Start/End, PartyInfo (naam + PartyId/OIN + Endpoint + certificaatdetectie)
- [x] Visuele netwerk-kaart: partij-kaarten met OIN, endpoint-badge en certificaat-badge,
  verbonden met een "ebMS 2.0"-lijn
- [x] JS-syntax gevalideerd via `node --check`; HTML-tags balans gecontroleerd
- **Afwijking van opdracht (bewust, na code-inspectie):** `cpa-service`'s `POST /api/cpa` accepteert
  alléén JSON `CpaDto` (`cpaId`, `cpaXml`, `status`, `startDate`, `endDate`) — geen raw
  `Content-Type: application/xml`-body. De dashboard-JS parsed de XML client-side en verzendt het
  resultaat als JSON naar `/api/cpa`; dit is de enige manier waarop de upload met de bestaande
  backend werkt. Geen backend-wijzigingen nodig.
- **Bekende infra-aanname (niet opgelost, buiten scope):** de Helm-ingress van `ebms-orchestrator`
  routeert alleen `/soap/ebms`; er is geen Kong-route naar `cpa-service` op `/api/cpa` in het huidige
  chart. Als de orchestrator en cpa-service los van elkaar draaien zonder gedeelde ingress-route,
  moet de gebruiker zelf `/api/cpa` proxyen naar `cpa-service:8081`, of de dashboard-fetch-URL
  aanpassen naar een absolute cpa-service-URL.

#### Kong CPA-route toegevoegd (opgelost – augustus 2026)
- [x] `helm/charts/ebms-orchestrator/templates/ingress.yaml` – extra path-regel per host:
  `/api/cpa` (Prefix) → backend-service `cpa-service` i.p.v. de orchestrator-service, binnen
  dezelfde Ingress (zelfde origin als het admin-dashboard, dus geen CORS nodig)
  - `strip-path: "false"` (bestaande annotatie) behoudt het volledige pad, wat exact aansluit op
    `CpaController`'s `@RequestMapping("/api/cpa")` — geen path-rewrite nodig
- [x] `helm/values.yaml` – nieuw blok `ebms-orchestrator.ingress.cpaServiceRoute`:
  `enabled`, `path: /api/cpa`, `pathType: Prefix`, `serviceName` (leeg = auto `<release>-cpa-service`),
  `servicePort: 8081`
- **Let op (pre-existing, niet gewijzigd):** `CPA_SERVICE_URL` default in values.yaml is
  `http://cpa-service:8081`, maar cpa-service's Helm-fullname zonder `nameOverride` is
  `<release-name>-cpa-service`. Dit is een bestaande naamgevings-mismatch los van deze taak; de
  nieuwe ingress-route rekent daarom met `<release-name>-cpa-service` (override via
  `cpaServiceRoute.serviceName` indien de release-naam afwijkt).
- Kon niet valideren met `helm template` (geen helm/kubectl in deze sandbox) — YAML-indentatie en
  Go-template `if`/`range`/`end`-balans handmatig gecontroleerd.

#### Bugfixes na live-test in HAVEN k3s v8 (opgelost – augustus 2026)
- [x] `static/admin/index.html` – `partyName` werd niet gevonden omdat het een ATTRIBUUT is op
  `<tp:PartyInfo>` (bv. `tp:partyName="..."`), geen child-element. Fix: leest nu eerst
  `getAttribute("tp:partyName")`, dan `"partyName"`, dan `"PartyName"` (fallback-keten behouden)
- [x] `controller/MessageController.java` + `repository/EbmsMessageRepository.java` – bestaande
  `findAll(pageable)` had géén richting-filter (dus toonde al INBOUND+OUTBOUND); expliciet gemaakt
  door een optionele `?direction=INBOUND|OUTBOUND` query-param toe te voegen
  (`EbmsMessageRepository.findByDirection`) terwijl het endpoint zonder param nog steeds ALLE
  berichten teruggeeft — verwijdert elke ambiguïteit over de "alle berichten"-garantie
- JS-syntax herverifieerd via `node --check` na de partyName-fix

### v9-deployment fixes (HAVEN k3s) – augustus 2026
- [x] `XmlSigningService.sign()` (crypto-service) – SOAP-aware handtekening-parent: zoekt eerst
  `soapenv:Header`/`SOAP-ENV:Header` (SOAP 1.1 + 1.2 namespaces + prefix-fallbacks) en plaatst
  `<ds:Signature>` daar i.p.v. direct onder `soapenv:Envelope` (root). Root blijft fallback voor
  niet-SOAP XML. Lost schema-violation op waardoor SAAJ/CXF de handtekening bij ontvangst
  stilletjes verwierp.
- [x] `helm/values.yaml` – `/admin` en `/api/admin` toegevoegd aan
  `ebms-orchestrator.ingress.hosts[0].paths` (admin-dashboard + REST-API bereikbaar via Kong)
- [x] `deployment-guide-haven-openshift.md` (NIEUW, project-root) – keystore Secret-volume
  correctie (i.p.v. lege PVC), Kong route-tabel (`/soap/ebms`, `/admin`, `/api/admin`, `/api/cpa`),
  E2E-validatiestappen voor outbound signing + inbound verificatie + mTLS
- **Niet opgelost (bewust, buiten scope – alleen gedocumenteerd):** de Helm-charts van
  `crypto-service`/`ebms-orchestrator` mounten nog steeds de lege PVC i.p.v. een Secret-volume voor
  de keystore. Zie backlog "Keystore Secret-volume Helm-fix".
- Kon niet compileren (geen JDK/Maven in sandbox) — testing_agent ingeschakeld voor verificatie.
- **Testing_agent verificatie (geslaagd):** JDK 21 + Maven 3.9.9 gedownload in sandbox; nieuwe
  `crypto-service/src/test/java/nl/logius/ebms/crypto/service/XmlSigningServiceTest.java` (5 JUnit 5
  tests: SOAP 1.1, SOAP 1.2, literal-tag fallback, non-SOAP root-fallback regressie, anti-regressie
  "Signature nooit direct onder Envelope"). `mvn test` → BUILD SUCCESS, 5/5 groen. Bevestigd:
  `Signature.parentNode` = SOAP Header (niet Envelope) voor SOAP-input; root-fallback ongewijzigd
  voor niet-SOAP XML. Geen `retest_needed`.
### Fix: rauwe XML-capture voor XML-DSig verificatie (HAVEN v9 – augustus 2026)
- **Root cause (bevestigd via crypto-service verify-logs, valid=false):** `EbmsMessageProvider`
  bouwde `rawSoap` via `soapHelper.soapToString(request)` = `SOAPMessage.writeTo()` op het reeds
  SAAJ-geparseerde object — een herserialisatie die de infoset kan wijzigen (whitespace/MIME-framing),
  wat de C14N-gebaseerde digest bij XML-DSig verificatie liet mismatchen.
- [x] `soap/RawPayloadCaptureInterceptor.java` (NIEUW) – CXF `AbstractPhaseInterceptor<Message>` op
  `Phase.RECEIVE`; cachet de rauwe HTTP-body via `CachedOutputStream` vóór SAAJ-parsing, zet 'm op
  `Exchange` (`RAW_XML_PAYLOAD`), en herstelt een verse leesbare `InputStream` voor de SOAP-parser.
  Drie onafhankelijke try/catch-stages (cache/extract/reset) loggen WARN i.p.v. te falen (Fault) —
  degradeert netjes naar de `soapToString()`-fallback. Charset volgt `Message.ENCODING`, met
  UTF-8 fallback.
- [x] `config/CxfEndpointConfig.java` – `endpoint.getInInterceptors().add(new RawPayloadCaptureInterceptor())`
  vóór `publish("/ebms")`.
- [x] `soap/EbmsMessageProvider.java` – nieuwe `extractRawXmlPayload()` leest
  `wsContext.getMessageContext().get(RAW_XML_PAYLOAD)` i.p.v. rechtstreeks `soapToString()`; fallback
  behouden. Ping/ACK-paden ongewijzigd (roepen deze methode niet aan).
- **Testing_agent verificatie (geslaagd, 2 runs):** iteratie 11 – 4 nieuwe JUnit 5 tests, bytecode-
  geverifieerd dat CXF 4.1.8's `WrappedMessageContext.get()` doorschakelt naar `Exchange.get()`
  (Exchange→WebServiceContext-propagatie bevestigd, niet enkel aangenomen). Iteratie 12 (na hardening-
  refactor) – 5/5 tests groen, incl. nieuwe IOException-degradatietest. Geen `retest_needed`.

### Fix: status-mismatch tussen DB en admin-API (augustus 2026)
- **Gebruikers-hypothesen gecontroleerd en NIET de oorzaak (met bewijs):** `MessageController`/
  `MessageDto` hebben geen hardcoded "PROCESSING" of null-fallback (`page.map(MessageDto::from)` →
  `e.getStatus()` direct); `EbmsMessageEntity.status` had al `@Enumerated(EnumType.STRING)`.
- **Werkelijke root cause (gevonden via code-analyse):** `OutboundMessageService.handleOutboundMessage()`
  is `@Transactional`, maar de try/catch rond signing/encryptie/verzenden vangt exceptions ZELF af
  (voor AMQP nack/requeue) zonder de exception te laten propageren. Spring's `@Transactional` rolt
  alleen terug bij een propagerende exception — hier COMMIT de transactie dus alsnog, met de entity
  stilletjes vast op `PROCESSING` (gezet vóór de fout), terwijl RabbitMQ het bericht requeue't.
- [x] `OutboundMessageService.java` – beide catch-blocks roepen nu
  `TransactionAspectSupport.currentTransactionStatus().setRollbackOnly()` vóór `nack()`, zodat een
  mislukte verwerking de HELE transactie terugdraait (inclusief de eerdere PROCESSING-persist) i.p.v.
  een verweesde rij achter te laten.
- [x] `EbmsMessageEntity.java` – `@Version private Long version` toegevoegd (optimistic locking),
  voorkomt lost-updates bij gelijktijdige verwerking van dezelfde messageId (RabbitMQ redelivery).
- [x] `V3__add_message_version.sql` (NIEUW) – `ALTER TABLE ebms_message ADD COLUMN IF NOT EXISTS
  version BIGINT NOT NULL DEFAULT 0`.
- **Testing_agent verificatie (geslaagd):** 4/4 Mockito-tests groen (`OutboundMessageServiceRollbackTest`)
  — bevestigt `setRollbackOnly()` wordt exact 1x aangeroepen bij falen (geen finale save), happy-path
  ongewijzigd (2 saves, ack, geen rollback). **Restrisico (expliciet gemeld door testing_agent):** geen
  Docker/Testcontainers beschikbaar in de sandbox, dus de DB-niveau assertie ("rij bestaat niet meer
  na rollback") is NIET end-to-end getest — enkel via Mockito + Spring's gedocumenteerde
  `setRollbackOnly()`-contract. Aanbevolen: CI met Docker draait dit end-to-end.

### Fix: schema-mismatch tussen Hibernate en Flyway (augustus 2026)
- **Root cause (gevonden door gebruiker via directe SQL-analyse):** twee schema's voor dezelfde
  tabel — `orchestrator.ebms_message` (4 correcte DELIVERED-rijen, geschreven vóór/via Flyway, dat
  de connectie's `currentSchema=orchestrator` search_path volgt) vs. `public.ebms_message` (2
  verweesde PROCESSING-rijen). Oorzaak: `application.yml` had hardcoded
  `hibernate.default_schema: public`, wat Hibernate dwingt élke SQL-query te prefixen met
  `public.` — ONGEACHT de JDBC-connectie's `currentSchema`-parameter.
- [x] `application.yml` – `hibernate.default_schema: public` → `${SPRING_JPA_DEFAULT_SCHEMA:}`
  (leeg default = Hibernate qualificeert geen schema meer, volgt volledig de JDBC search_path;
  optionele env-var override blijft mogelijk voor toekomstige multi-tenant-scenario's).
- **Scope bevestigd generiek:** geen entity had al een hardcoded schema-attribuut;
  cpa-service/crypto-service hadden nooit een `default_schema`-override — enkel deze ene regel
  was het probleem.
- **Gebruikerskeuze:** de 2 verweesde `PROCESSING`-rijen in `public.ebms_message` blijven bewust
  onaangeroerd (geen data-migratie in scope).
- **Testing_agent verificatie (geslaagd):** 4/4 nieuwe unit tests; YAML-parsing bevestigd; Hibernate
  6.6.4.Final bytecode-analyse bevestigt dat een lege string voor `default_schema` door
  `Identifier.toIdentifier()`/`StringHelper.isEmpty()` als `null` behandeld wordt — geen risico op
  een malformed `.tablename`-identifier. Geen `retest_needed`. Restrisico: geen Docker/Testcontainers
  in sandbox, dus geen live 2-schema Postgres-test uitgevoerd (aanbevolen in CI).

### Release 1.1 – Dynamic mTLS, Anti-Spoofing & Watchdog (voltooid – augustus 2026)

#### Task 1 – Outbound mTLS Client met dynamische CPA-trust
- [x] `common/model/cpa/PartnerCertificateDto.java` (NIEUW) – DTO voor cpa-service's
  `GET /api/cpa/{cpaId}/certificates/{partyId}` respons
- [x] `service/CpaValidationService.getPartnerCertificates(cpaId, partyId)` – haalt geldige
  partnercertificaten op; fail-closed (`CERTIFICATE_NOT_FOUND` / `CPA_SERVICE_UNAVAILABLE`)
- [x] `soap/OutboundSoapClient.send(endpointUrl, rawSoapXml, cpaId, toPartyId)` – nieuwe 4-arg
  signatuur; voor HTTPS-endpoints wordt de trust dynamisch opgebouwd (in-memory PKCS12
  trust-anchors uit CPA-certificaten) i.p.v. een statische truststore; lokale keystore blijft
  voor de client-identity (key material). Zonder geldig certificaat: bericht faalt direct
  (gebruikerskeuze, geen fallback).
- [x] `OutboundPipelineIntegrationTest` + `OutboundMessageServiceRollbackTest` – bijgewerkt naar
  4-arg `send()` mocks/verifies.

#### Task 2 – Inbound OIN-validatie (Anti-Spoofing)
- [x] `service/OrchestratorService.validateInboundOin()` – nieuwe stap 0 vóór CPA-validatie:
  vergelijkt gateway-OIN (`X-Forwarded-Client-OIN`) met `eb:From/PartyId`; bij mismatch of
  ontbrekende header (indien `ebms.security.enforce-inbound-oin-validation=true`, standaard)
  wordt het bericht als FAILED gepersisteerd + `EbmsException("SecurityFailure", ...)` gegooid
- [x] `soap/EbmsMessageProvider` – nieuwe `catch (EbmsException e)` vertaalt `errorCode` naar een
  ebXML SOAP Fault (i.p.v. generieke "Unknown")
- [x] `entity/EbmsMessageEntity.errorMessage` (NIEUW veld) + `V4__add_error_message.sql`

#### Task 3 – Transient Status & Watchdog Reconciliator
- [x] `scheduler/MessageStatusReconciliationScheduler.java` (NIEUW) – `@Scheduled` (standaard elke
  5 min, `ebms.watchdog.check-interval-ms`) markeert berichten die langer dan
  `ebms.watchdog.stuck-processing-timeout-minutes` (standaard 5) vaststaan op PROCESSING als
  FAILED met verklarende `errorMessage`
- [x] `repository/EbmsMessageRepository.findStuckProcessingMessages(threshold)` (NIEUW)

- **Testing_agent verificatie (geslaagd):** JDK 21 + Maven 3.9.9; `mvn compile`/`test-compile`
  SUCCESS voor ebms-common, cpa-service, ebms-orchestrator. 3 nieuwe Mockito-testklassen
  (`OutboundSoapClientDynamicTrustTest`, `OrchestratorServiceAntiSpoofingTest`,
  `MessageStatusReconciliationSchedulerTest`, 9 tests) + volledige bestaande non-Testcontainers
  suite: 22/22 groen, geen regressies. Testcontainers-tests (Docker) niet uitgevoerd in sandbox
  (bekende restrictie) – aanbevolen in CI.
- **Openstaand (bewust uitgesteld, gebruikerskeuze):** Helm-chart keystore Secret-volume-fix
  (i.p.v. lege PVC) – zie eerdere backlog-notitie, nog niet opgepakt.

### CPA update-endpoints: PUT (overwrite) + PATCH /status (voltooid – augustus 2026)

Gebruiker constateerde: cpa-service had geen PUT/update endpoint (alleen POST-create + DELETE).
- [x] `cpa-service/dto/StatusUpdateRequest.java` (NIEUW) – `{status: String}` request-body
- [x] `CpaService.update(cpaId, dto)` – volledige overwrite (description, startDate, endDate,
  status, cpaXml); cpaId/createdAt blijven ongewijzigd; preserveert `version` als
  `dto.getVersion()` null is; `@CacheEvict(cpa-by-id)`
- [x] `CpaService.updateStatus(cpaId, status)` – Active/Suspend-toggle, valideert tegen
  `{ACTIVE, SUSPENDED}` (null-safe na bugfix), `@CacheEvict(cpa-by-id)`
- [x] `CpaController` – `PUT /api/cpa/{cpaId}` en `PATCH /api/cpa/{cpaId}/status` (nieuw)
- [x] Admin-dashboard (`static/admin/index.html`, CPA Beheer-tab):
  - "Overschrijf-prompt" modal (`overwrite-confirm-modal`) bij duplicaat-cpaId tijdens upload –
    checkt via GET of CPA al bestaat, toont modal, roept bij bevestiging PUT aan i.p.v. POST
  - Status-toggle (Active/Suspend) in de CPA-detailkaart (`cpa-status-toggle-*`), roept PATCH aan
- **Bugfix tijdens testing:** `updateStatus(cpaId, null)` gooide `NullPointerException`
  (`Set.of(...).contains(null)`) i.p.v. `EbmsException(INVALID_STATUS)` → HTTP 500 i.p.v. 400.
  Opgelost met een expliciete null-check vóór de `Set.contains()`-aanroep.
- **Testing_agent verificatie (geslaagd, 2 runs):** backend 17/17 tests groen (Mockito +
  `@WebMvcTest`), frontend 6/6 Playwright-flows groen (upload nieuw/bestaand, modal
  confirm/cancel, status-toggle). Geen regressies.

### CPA-partij XML-synchronisatie (voltooid – augustus 2026)

Gebruiker constateerde: `cpa_party` werd nooit gevuld uit `cpaXml` (bij POST noch PUT) –
`CpaMapper.toEntity()` had `@Mapping(target="parties", ignore=true)`.
- [x] `cpa-service/util/CpaPartyXmlParser.java` (NIEUW) – namespace-agnostisch
  (`getElementsByTagNameNS("*", ...)`) parsen van `<PartyInfo>`/`<PartyId>` (+ optioneel
  `<CollaborationRole>/<Role>/<ServiceBinding>/<Service>`); XXE-veilig (DOCTYPE/externe
  entities uitgeschakeld); fail-safe (retourneert lege lijst bij parsefout, CPA blijft geldig)
- [x] `CpaService.syncParties()` (NIEUW, private) – reconcileert `cpaEntity.getParties()` met de
  geparste lijst: verwijdert (JPA orphan-removal), werkt bestaand bij, voegt nieuw toe;
  aangeroepen vanuit zowel `create()` als `update()` zodat de DB 100% consistent blijft met de
  laatst geüploade `cpaXml`
- **Testing_agent verificatie (geslaagd):** 33/33 tests (12 nieuw voor de parser, 5 nieuw voor
  `syncParties`-gedrag, 16 bestaand herverifieerd). Geen regressies. Testcontainers/Docker nog
  niet beschikbaar in sandbox (bekende restrictie) – party-sync integratietest aanbevolen in CI.
- Kleine defensieve fix uit code review toegepast: `Collectors.toMap()` merge-functie tegen
  dubbele partyId's (DB unique-constraint voorkomt dit al, maar nu ook JVM-safe).

### CPA-certificaat XML-synchronisatie (voltooid – augustus 2026)

Vervolg op partij-sync: certificaten staan al expliciet ingesloten in de CPA XML
(`<Certificate>`/`<X509Certificate>` binnen `<PartyInfo>`), dus "auto-suggest matching" was
overbodig — in plaats daarvan volledige auto-sync, net als bij partijen.
- [x] `CpaPartyXmlParser.parseCertificates(cpaXml, cpaId)` (NIEUW) – extraheert per partij
  ingesloten certificaten; `validFrom`/`validUntil` komen uit het echte X.509-certificaat
  (niet gegokt uit XML); `certificateAlias` = `certId`-attribuut of fallback; `certificateUsage`
  heuristiek op basis van alias (sign/encrypt)
- [x] `CpaService.syncCertificates()` (NIEUW, private) – volledige reconciliatie tegen
  `partner_certificate` op sleutel `(partyId, certificateAlias)`: verwijderen/bijwerken/toevoegen,
  aangeroepen vanuit zowel `create()` als `update()`
- [x] `PartnerCertificateRepository.findByCpaId()` (NIEUW)
- **Gebruikerskeuze:** XML is single source of truth – een handmatig via
  `POST /api/cpa/{cpaId}/certificates` toegevoegd certificaat dat niet in de XML voorkomt,
  wordt bij de volgende create/update van die CPA verwijderd (bewust, expliciet gekozen).
- **Testing_agent verificatie (geslaagd):** 58/58 tests (25 nieuw incl. echte X.509-certs via
  test-scoped BouncyCastle, 33 regressie herverifieerd). Geen kritieke issues. Testcontainers
  nog niet beschikbaar in sandbox (bekende restrictie, pre-existing).

### Bugfix: inbound-berichten ten onrechte via outbound-retry geloopt (voltooid – augustus 2026)

Gebruiker meldde vanuit eigen testomgeving (karavan-db/RabbitMQ, buiten deze sandbox): een
INBOUND bericht dat vastzat op PROCESSING liep elke ~10 minuten in een eindeloze foutloop
(watchdog → FAILED → retry → outbound-afwijzing "ontbrekende header" → watchdog vangt opnieuw).
3 grondoorzaken gevonden en alle 3 gefixt (gebruikerskeuze: volledige scope):
- [x] `EbmsMessageRepository.findMessagesForRetry()` filterde nooit op `direction` – INBOUND
  FAILED-rijen werden als OUTBOUND-retry-kandidaat behandeld. Nu `AND m.direction = 'OUTBOUND'`.
- [x] `OrchestratorService.retryFailedMessages()` bouwde een `EbmsOutboundMessage` met alleen
  `messageId`+`scheduledAt` (geen header) – zelfs een legitieme OUTBOUND-retry werd daardoor
  altijd afgewezen. Nieuwe `buildRetryHeader()` reconstrueert de volledige `EbxmlMessageHeader`
  (partijen, service/actie, messageInfo, ackRequested) uit de gepersisteerde entity.
- [x] `MessageStatusReconciliationScheduler` gebruikte één 5-min-threshold voor beide richtingen.
  Er is nog geen `@RabbitListener` op de `ebms.inbound.messages` queue (bevestigd via grep) –
  INBOUND kan dus legitiem langer op PROCESSING staan. Nieuwe aparte, langere threshold
  `ebms.watchdog.inbound-stuck-processing-timeout-minutes` (standaard 30 min).
- **Bekende, bewust niet meegenomen productgap:** er is nog geen consument voor
  `ebms.inbound.messages` (bijv. de nog te bouwen auditor-service) – los werkitem.
- **Testing_agent verificatie (geslaagd):** 28/28 non-Docker unit tests groen (incl. 4 nieuwe
  gerichte tests voor header-reconstructie via `ArgumentCaptor` op `RabbitTemplate`, 3 herschreven
  watchdog-tests). Testcontainers-tests (3) nog niet uitvoerbaar in sandbox (bekende restrictie).
- Losstaand gevonden (niet gerelateerd): gebruikers eigen bash-testscript publiceerde outbound
  test-berichten naar het verkeerde exchange/routing-key (`amq.default`+`ebms.outbound` i.p.v.
  `ebms.exchange`+`outbound`) – gebruiker fixt dit zelf in het testscript, geen app-wijziging.

### Bugfix: CPA admin UI toonde "(onbekende partij)" i.p.v. organisatienaam (voltooid – augustus 2026)
- Root cause: `parseCpaXml()` in `admin/index.html` gebruikte hardcoded prefix-checks
  (`p.getAttribute('tp:partyName') || p.getAttribute('partyName') || p.getAttribute('PartyName')`)
  – faalde zodra het CPA-document een ander/geen namespace-prefix gebruikte op het
  `partyName`-attribuut van `<PartyInfo>`.
- [x] Nieuwe namespace-agnostische helper `getLenientAttribute(element, attributeName)` toegevoegd
  in `admin/index.html` (spiegelt bestaande server-side `CpaPartyXmlParser.getLenientAttribute`),
  itereert over `element.attributes` en matcht op lokale naam (na `:`), case-insensitief.
- **Gebruikerskeuze:** alleen `partyName`-extractie gefixt; `cpaId`-extractie (zelfde
  kwetsbaarheidspatroon) bewust ongewijzigd gelaten op verzoek van gebruiker.
- **Testing_agent verificatie (geslaagd):** 3/3 CPA XML-varianten (geen prefix, `tp:` prefix,
  willekeurig `cpa:` prefix) tonen correcte organisatienaam. Geen regressies op cpaId/status/
  data/OIN/endpoint/certificaat-rendering. Bekend, niet-gerelateerd pre-existing gedrag genoteerd:
  bij 1 partij in de CPA dupliceert `renderNetworkMap` deze partij als zowel sender als receiver.
- Platform-vraag (niet code-gerelateerd): gebruiker vroeg of de ongebruikte scaffold-mappen
  `/app/frontend` (React) en `/app/backend` (FastAPI) verwijderd kunnen worden, omdat dit Java-
  project ze niet gebruikt. Support bevestigde dat Java/Spring Boot geen officieel ondersteunde
  stack is en kon niet garanderen dat verwijderen veilig is voor preview/health-checks/deployment
  → geëscaleerd naar support@emergent.sh, mappen vooralsnog ongewijzigd gelaten.

### Bugfix: CPA overschrijven gaf HTTP 409 in plaats van PUT (voltooid – augustus 2026)
- Root cause: zelfde patroon als de partyName-bug, maar op `cpaId`. `parseCpaXml()` gebruikte
  `root.getAttribute('cpaid') || root.getAttribute('cpaId')` – faalde bij een namespace-prefix op
  het `cpaId`-attribuut (bv. `tp:cpaId`). Resultaat: UI parsede `(onbekend)`, GET-existence-check
  gaf 404, UI koos de POST-tak, backend zag de échte (correct geparste) cpaId al bestaan → 409
  `CPA_ALREADY_EXISTS`.
- [x] `cpaId`-extractie hergebruikt nu dezelfde `getLenientAttribute()` helper als de partyName-fix.
- [x] **Nieuw:** "CPA verwijderen"-knop toegevoegd in admin UI (`cpa-delete-button`), met
  bevestigingsmodal (`delete-confirm-modal`), gekoppeld aan bestaande backend
  `DELETE /api/cpa/{cpaId}` (bestond al, had alleen geen UI-knop). Na verwijderen wordt de UI
  volledig gereset (meta/netwerkkaart/status-toggle/upload-knop).
- **Testing_agent verificatie (geslaagd, front-end):** 3/3 namespace-varianten (`tp:`, geen prefix,
  `cpa:`) doorlopen upload→409-vermeden→overschrijf-modal→PUT met nieuwe einddatum, en volledige
  delete-flow (confirm/cancel/reset/404-na-delete). Getest via een fetch-mock die het echte
  cpa-service-contract nabootst (Java-stack niet draaiend te krijgen in test-pod: geen
  docker/postgres/rabbitmq beschikbaar, alleen openjdk-17+maven). **Live PUT/DELETE dus niet tegen
  de echte Spring Boot-service getest**, wel tegen de exacte API-contracten uit `CpaController`/
  `CpaService`.
- **Bekend, niet opgelost (gerapporteerd door testing_agent, buiten scope van deze fix):**
  `Status@value`, `PartyId@type`, `Endpoint@uri` gebruiken nog plain `getAttribute()`/
  `getElementsByTagNameNS` en zouden bij een geprefixed CPA-document (bv. `tp:value`, `tp:type`,
  `tp:uri`) leeg terugkomen in de CPA-details UI. Zelfde bugpatroon, nog niet gefixed – kandidaat
  voor een volgende beurt als gebruiker dit ook wil oplossen.

### Bugfix: CPA overschrijven (PUT) gaf HTTP 500 na succesvolle DB-save (voltooid – september 2026)
- Root cause: `@CacheEvict(value = "cpa-by-id", key = "#cpaIdFromXml")` op `CpaService.update()`
  verwees naar `cpaIdFromXml`, een **lokale variabele** (pas berekend binnen de methode-body),
  niet naar een methode-parameter. Spring's cache-SpEL kan alleen parameters/`#result` lezen →
  key evalueerde naar `null` → `IllegalArgumentException` ná de (al succesvolle) DB-save, dus de
  gebruiker zag een 500 terwijl de CPA-update al was doorgevoerd (bevestigd door reproductietest).
- [x] Fix: `key = "#result.cpaId"` (post-invocation referentie naar het teruggegeven CpaDto,
  geldig omdat `@CacheEvict` standaard `beforeInvocation=false` gebruikt).
- **Testing_agent verificatie (geslaagd):** nieuwe `CpaServiceUpdateCacheEvictTest` (met échte
  Spring cache-proxy via `@EnableCaching` + `ConcurrentMapCacheManager` – bestaande pure
  Mockito-tests missen dit soort AOP-bugs) reproduceert de exacte crash met de oude key en slaagt
  met de fix. 79/79 cpa-service tests groen. Bijkomende infra-fix: `cpa-service/pom.xml` erfde
  de `maven-compiler-plugin`-config niet van de root-`pluginManagement`, waardoor Lombok's
  annotation processor bij een schone build niet actief was – geactiveerd, los van deze bug.
- **Werkafspraak (vanaf september 2026):** vóór elke wijziging eerst impact (bestanden/
  componenten/risico) uitleggen en op akkoord wachten voordat de wijziging wordt uitgevoerd.

### P1 – CPA delivery-channel auto-sync uit XML + UI-inzicht (GEPARKEERD IN BACKLOG)
- **Akkoord (september 2026):** gebruiker wil `cpa_delivery_channel` automatisch vullen uit
  `cpaXml` (zelfde patroon als `cpa_party`/`partner_certificate`) + een "Afleverkanalen"-sectie
  in de admin UI. Impact-analyse en aanpak goedgekeurd (nieuwe `parseDeliveryChannels()` in
  `CpaPartyXmlParser`, nieuwe `syncDeliveryChannels()` in `CpaService` aangeroepen vanuit
  `create()`/`update()`, `dk_profile` afgeleid via heuristiek op RM/NonRepudiation/
  DigitalEnvelope-elementen met fallback `osb-be`). **Status: geparkeerd, nog niet gebouwd.**
- **Referentie-vergelijking uitgevoerd (t.o.v. `eluinstra/ebms-core` API-doc):** zie
  `CHANGELOG`-sectie september 2026 voor volledige dekking-analyse. Belangrijkste gevonden gaps:
  `UrlMappingService`-equivalent (CPA endpoint-override zonder CPA te wijzigen, relevant voor
  Logius-certificeringsomgeving) en `CertificateMappingService`-equivalent (generieke
  certificaat-override los van CPA) ontbreken volledig. `sendMessage`/`getUnprocessedMessageIds`/
  events-polling zijn bewust anders opgelost (event-driven RabbitMQ i.p.v. RPC/poll) — geen gap,
  architectuurkeuze.

### Werkafspraak (vanaf september 2026)
- Vóór elke feature/wijziging eerst impact (bestanden/componenten/aannames/risico) uitleggen via
  `ask_human` en op akkoord wachten voordat iets wordt geïmplementeerd.

### Feature: CPA delivery-channel auto-sync uit XML + UI-inzicht (voltooid – september 2026)
- [x] `CpaPartyXmlParser.parseDeliveryChannels()`: leest per partij `<DeliveryChannel channelId>`
  + gekoppelde `<Transport>` (endpoint-URL) en `<DocExchange>` (Reliable Messaging retries/
  interval/persistDuration, plus sign/encrypt-detectie via NonRepudiation/DigitalEnvelope).
  `dkProfile` afgeleid via `guessDkProfile()`: enc → `-e`, sign (zonder enc) → `-s`, RM zonder
  sign/enc → `osb-rm`, niets gevonden → `osb-be` (fallback).
- [x] `CpaService.syncDeliveryChannels()` aangeroepen vanuit `create()` en `update()`, zelfde
  XML-is-single-source-of-truth-patroon als partijen/certificaten (natuurlijke sleutel
  `partyId::channelId`).
- [x] Nieuwe "Afleverkanalen"-kaart in de admin UI (`cpa-channels-table`), gevuld via
  `GET /api/cpa/{cpaId}/channels` na upload/overschrijven/ophalen, reset bij verwijderen.
- **Testing_agent verificatie (geslaagd):** 22 nieuwe tests (16 parser + 6 service), 101/101
  cpa-service tests groen. Dekt: RM+sign+encrypt-matrix, ISO-8601 én plein-seconden duur-parsing,
  fallback zonder DocExchange, 2-partijen-isolatie (geen ID-lekkage tussen partijen), tp:-
  namespace-prefix op elementen én attributen, en de "handmatig toegevoegd kanaal verdwijnt bij
  volgende sync"-regel. Frontend: lege-staat, fetch-na-upload/fetch-na-ophalen, reset-na-delete.
- **Bekende beperking (heuristiek, niet garantie):** `dkProfile` is niet letterlijk in generieke
  ebXML CPPA aanwezig; als een echte CPA een jaar/maand-ISO-duur (`P1Y`) gebruikt i.p.v.
  seconden-schaal, blijft dat veld `null` (buiten scope, CPPA verwacht seconden-schaal).

### P1 – Outbound messageId-robuustheid + poison-pill loop bij ontbrekend messageId (GEPARKEERD IN BACKLOG)
- **Gevonden (september 2026, via een e2e-testscript van gebruiker):** `EbmsOutboundMessage.messageId`
  (top-level AMQP-veld, gebruikt door `OutboundMessageService`/`CryptoServiceClient` voor
  logging/idempotency/audit) is een ANDER veld dan `header.messageInfo.messageId` (het echte
  ebXML-envelope MessageId). Een producer die alleen de genestelde `header.messageInfo.messageId`
  vult (logisch, dat is de correcte ebXML-plek) laat het top-level veld `null` → crasht met een
  `NullPointerException` in `CryptoServiceClient.sign()` (`Map.of()` accepteert geen null-waarden)
  → misleidende foutmelding `"crypto-service onbereikbaar: null"` (was nooit een netwerkfout, de
  call kwam er nooit; DNS/TCP-connectiviteit naar crypto-service is bevestigd gezond).
- **Extra gevonden: infinite-retry-loop.** `XmlSecurityException` krijgt altijd errorcode
  `SecurityFailure`, die niet in `NON_RETRYABLE_ERROR_CODES` staat → `nack(requeue=true)` →
  RabbitMQ herlevert onmiddellijk (sub-second tight loop in de logs) een bericht dat sowieso nooit
  kan slagen (structurele datafout, geen tijdelijke crypto-service-uitval).
- **Status (december 2026): opgelost.** `OutboundMessageService.resolveMessageId` valt terug op `header.messageInfo.messageId`; ontbreken beide, dan `nack` zonder requeue (DLQ). `SecurityFailure` staat in `NON_RETRYABLE_ERROR_CODES`.
- **Akkoord (geparkeerd, nog niet gebouwd):** optie A — `OutboundMessageService` valt terug op
  `header.getMessageInfo().getMessageId()` als het top-level `messageId` ontbreekt, zodat
  producenten het niet dubbel hoeven aan te leveren. (Optie B – vroege validatie/nack-zonder-
  requeue bij écht beide ontbrekend – nog niet definitief gekozen, apart te bespreken.)
- **Los aandachtspunt, niet backlog-item maar noteren:** testscript van gebruiker gebruikte ook een
  top-level `payload`-key (ruwe XML-string) — `EbmsOutboundMessage` heeft geen `payload`-veld,
  alleen `payloadRef`/`payloadContentType`. Wordt nu stilletjes genegeerd door Jackson. Gebruiker
  fixt eigen testscript eerst.

### Kritieke bugfix: falende outbound-berichten spoorloos verdwenen (Fase 1/2 – september 2026)
- **Root cause:** `OutboundMessageService.handleOutboundMessage()` stond onder één `@Transactional`
  en riep `setRollbackOnly()` aan in de catch-blokken. Elke fout ná de eerste persist (signing-
  NPE, encryptie-fout, verzend-fout) rolde de **volledige transactie terug**, inclusief de net
  geschreven PROCESSING-rij. Gevolg: falende outbound-berichten lieten NUL sporen achter in
  `ebms_message`/de admin-UI, en `retryFailedMessages()` had nooit FAILED-rijen om te herpogen.
- **Directe aanleiding:** gebruiker vond dit via een eigen K8s-testbericht waarbij `messageId`
  alleen genest in `header.messageInfo.messageId` stond (niet top-level op `EbmsOutboundMessage`)
  → `NullPointerException` in `CryptoServiceClient.sign()` (`Map.of()` accepteert geen null) →
  misleidende `"crypto-service onbereikbaar: null"` (nooit een netwerkfout; DNS/TCP naar
  crypto-service bleek gezond via `nslookup`/`nc -zv`).
- [x] **Nieuw:** `OutboundMessageTrackingService` — 3 methoden, elk
  `@Transactional(propagation = REQUIRES_NEW)`: `createOrUpdateProcessing` (idempotente upsert,
  aangeroepen zowel vóór als na signing/encryptie), `markSentOrDelivered`, `markFailed`. Elke
  schrijfactie committed nu onafhankelijk, ongeacht of de rest van de pijplijn faalt.
- [x] `handleOutboundMessage()` niet meer `@Transactional`; `resolveMessageId()` valt terug op
  `header.messageInfo.messageId` als het top-level AMQP-veld ontbreekt (conform ebMS2: de
  verzendende MSH mag/moet de MessageId toekennen); nack(requeue=false) zonder persist-poging als
  beide ontbreken (DB-kolom `message_id` is NOT NULL + UNIQUE).
- **Testing_agent verificatie:** 31/31 unit tests groen (Mockito, herschreven
  `OutboundMessageServiceRollbackTest` — nieuwe contract-tests voor markFailed/markSentOrDelivered/
  messageId-fallback/hard-reject). **Niet gedraaid:** de Testcontainers-integratietest
  (`OutboundPipelineIntegrationTest`, 10 scenario's) — geen Docker-daemon beschikbaar in de
  testomgeving. Code-review bevestigt dat deze test ongewijzigd zou moeten slagen; gebruiker gaat
  dit zelf in eigen K8s-cluster verifiëren (Fase 1 expliciet zo afgesproken).
- **Fase 2 (nog te doen, apart akkoord al gegeven):** zelfde architecturale fix toepassen op
  `OrchestratorService.processInboundMessage()` (nog kritischer: 5 validatiestappen — OIN-
  antispoofing, CPA-validatie, decryptie, handtekeningverificatie, duplicate-check — vóór persist,
  dus ook afgewezen/security-verdachte inbound-berichten laten momenteel geen spoor achter).

- **Fase 2 (inbound) – voltooid & unit-getest (september 2026):** zelfde patroon toegepast op
  `OrchestratorService.processInboundMessage()`. Nieuwe `InboundMessageTrackingService`
  (`persistReceived`/`markProcessing`/`persistFailed`, elk `REQUIRES_NEW`). `processInboundMessage()`
  niet meer `@Transactional`, try/catch met `DuplicateMessageException` eerst (geen dubbele
  FAILED-persist bij duplicaten), dan `EbmsException`/generieke `Exception` → beide roepen
  `persistFailed()` + `MESSAGE_REJECTED`-audit aan vóór het opnieuw gooien. `validateInboundOin`/
  `rejectSecurityFailure` vereenvoudigd (loggen+gooien, geen inline persist/audit meer — dat was
  toch al nutteloos want zat in dezelfde transactie die werd teruggerold).
  **Testing_agent:** 34/34 unit tests groen (Mockito). Docker/Testcontainers niet beschikbaar in
  sandbox (zelfde beperking als Fase 1) → `InboundPipelineIntegrationTest` (9 scenario's, incl. 2
  herschreven tests die nu een FAILED-rij met `errorMessage` verwachten i.p.v. "geen rij")
  compileert schoon maar niet end-to-end gedraaid. Gebruiker test dit zelf, zoals bij Fase 1.
  **Beide fases (outbound + inbound) nu klaar.**

### Kritieke bugfix: CXF wees élk echt inkomend SOAP-bericht af (MustUnderstand) – september 2026
- **Root cause:** CXF's ingebouwde `MustUnderstandEndingInterceptor` wijst een inkomend SOAP-
  bericht af als een header met `mustUnderstand="1"` door GEEN enkele geregistreerde interceptor
  als "begrepen" is gedeclareerd (via `getUnderstoodHeaders()`). `SoapHelper` zet dit attribuut op
  4 ebXML-headers (`MessageHeader`/`AckRequested`/`Acknowledgment`/`ErrorList`), maar niets
  declareerde dit richting CXF → **100% van echte inbound SOAP-traffic werd afgewezen**, nog
  vóórdat `EbmsMessageProvider.invoke()` (en daarmee alle CPA/OIN/crypto-logica) ooit werd
  aangeroepen. Gevonden via gebruikers eigen K8s-cluster (eerste échte HTTP-round-trip test ooit
  tegen dit endpoint — alle bestaande tests riepen `processInboundMessage()` rechtstreeks aan,
  wat de CXF-interceptorchain volledig omzeilt).
- [x] Nieuwe `EbxmlMustUnderstandInterceptor` (`AbstractSoapInterceptor`, `Phase.READ`,
  no-op `handleMessage`/`handleFault`) declareert 10 QNames in namespace
  `msg-header-2_0.xsd`: de 4 die we zelf versturen + 6 defensieve (OASIS ebMS v2.0: `SyncReply`,
  `TraceHeaderList`, `Via`, `MessageOrder`, `StatusRequest`, `StatusResponse`) die we zelf niet
  genereren maar een spec-conform partnersysteem wel kan meesturen. Geregistreerd op het `/ebms`-
  endpoint in `CxfEndpointConfig`, naast `RawPayloadCaptureInterceptor`.
- **Testing_agent verificatie (geslaagd, 35/35):** eerste échte over-the-wire HTTP/SOAP-test in
  deze repo — CXF Jetty-endpoint op random poort, raw SOAP via `HttpClient`. Reproduceert de bug
  zonder interceptor (exacte `SoapFault` uit de K8s-logs, `Provider.invoke()` nooit bereikt) én
  bevestigt de fix mét interceptor (`MessageHeader` alleen, en `MessageHeader`+`AckRequested`
  samen) — `Provider.invoke()` wordt nu bereikt.
- **Niet meegenomen (bewust, gebruiker akkoord):** WARN `"CXF HTTPConduit niet beschikbaar –
  fallback timeout: not a proxy instance"` in `OutboundSoapClient` — niet-kritiek, apart op te
  pakken indien gewenst.

### Kritieke bugfix: OIN-spoofing afwijzing verdween door messageId-botsing + ebXML ErrorList niet gedetecteerd (voltooid – september 2026)
- **Directe aanleiding:** gebruiker deed een self-loopback-test (outbound-bericht stuurt naar het
  eigen `/services/ebms`-endpoint) zonder `X-Forwarded-Client-OIN`-header; de afwijzing werd
  gelogd maar verscheen niet als FAILED-rij in `ebms_message`. Op verzoek van gebruiker eerst een
  volledige DevAgent-audit uitgevoerd tegen een functionele scenario-matrix (I-1 t/m I-8 inbound,
  O-1 t/m O-7 outbound) vóórdat er iets werd gefixed.
- **Root cause 1 (Bug A):** `InboundMessageTrackingService`/`OutboundMessageTrackingService`
  zochten via `findByMessageId()` zonder `direction`-filter. Bij een messageId-botsing tussen
  INBOUND en OUTBOUND (self-loopback) overschreef de inbound FAILED-write de bestaande OUTBOUND-rij.
- **Root cause 2 (Bug B, generiek – niet alleen loopback):** `OutboundSoapClient.send()` checkte
  alleen `SOAPBody#hasFault()`. `SoapHelper.createErrorResponse()` bouwt een ebXML `eb:ErrorList`
  in de SOAP-HEADER (geen native Fault) — elke ebXML-partnerafwijzing (SecurityFailure,
  ValueNotRecognized, etc.) werd daardoor als succesvolle `DELIVERED` geboekt.
- [x] `EbmsMessageRepository.findByMessageIdAndDirection(messageId, direction)` (NIEUW, vervangt
  het ongebruikte `findByMessageId`); `uq_message_id` blijft globaal uniek in de DB, dus een echte
  botsing geeft nu een zichtbare ERROR-log i.p.v. een stille overschrijving (`persistFailed`/
  `createOrUpdateProcessing` vangen `DataIntegrityViolationException` expliciet op)
- [x] `SoapHelper.parseErrorList()` + nested record `EbxmlError` (NIEUW) – detecteert `eb:ErrorList`
  in de SOAP-header; `OutboundSoapClient` gooit nu `EbmsException("PARTNER_REJECTED", ...)` i.p.v.
  het antwoord als succes te behandelen
- [x] `OutboundMessageService.NON_RETRYABLE_ERROR_CODES` uitgebreid met `PARTNER_REJECTED` (O-7)
  én `SecurityFailure` (O-5 – crypto/signing-fouten via `XmlSecurityException` requeueten anders
  oneindig bij een permanente fout, bv. onbekende key-alias)
- [x] I-7 (Dubbel Bericht): nieuwe kolommen `duplicate_count`/`last_duplicate_at` (`V5__add_
  duplicate_tracking.sql`) + `InboundMessageTrackingService.recordDuplicate()` – origineel bericht
  (status/content) blijft ongewijzigd, duplicaat-pogingen worden nu alsnog zichtbaar
- [x] I-1/I-2/I-3: `markProcessing` → `markDelivered` hernoemd, aangeroepen ná succesvolle AMQP-
  publish naar de inbound-queue (was voorheen PROCESSING, bleef daar voor altijd staan bij een
  best-effort/RM happy flow — geen enkele stap zette INBOUND ooit op DELIVERED)
- [x] `MessageDto` uitgebreid met `duplicateCount`/`lastDuplicateAt` (admin-API, geen UI-wijziging
  in deze beurt)
- **Bekende, bewust niet volledig opgeloste restrictie:** `message_id` is DB-globaal uniek (niet
  per richting) — bij een écht coïncidente messageId tussen INBOUND en OUTBOUND (alleen realistisch
  bij loopback-tests, niet in productie met gescheiden zender/ontvanger) blijft de INBOUND FAILED-
  write gedropt met alleen een ERROR-log (bewuste keuze: OUTBOUND-rij niet corrumperen). Optioneel
  vervolgwerk (nog niet gebouwd): Micrometer-counter voor dit geval i.p.v. enkel log-scraping.
- **Testing_agent verificatie (geslaagd):** `mvn -am compile` BUILD SUCCESS (4 modules); 47/47
  surefire-tests groen (12 nieuwe gerichte Mockito-tests + 35 bestaand, incl. migratie van 17
  Testcontainers-testcallsites naar `findByMessageIdAndDirection`). Geen Docker/RabbitMQ/Postgres
  end-to-end run (bekende sandbox-restrictie, zoals eerdere fases).

### Kritieke bugfix: mTLS "not a proxy instance" + saveAndFlush-regressie (voltooid – september 2026)
- **Directe aanleiding:** gebruiker deed een mTLS-ping naar een echte Digikoppeling/Logius
  compliance-voorziening en kreeg `MTLS_CONFIG_ERROR: not a proxy instance`; daarnaast bleek uit
  eigen K8s-logs dat de messageId-botsing (self-loopback, zie vorige fix) alsnog als "Interne
  verwerkingsfout" naar de partner lekte i.p.v. stil gelogd te worden.
- **Root cause 1 (regressie eigen fix):** `messageRepository.save()` in de
  `DataIntegrityViolationException`-catch-blokken (`persistFailed`/`createOrUpdateProcessing`)
  vangt de constraint-violation niet, omdat Hibernate de INSERT uitstelt tot flush-tijd (bij
  `@Transactional(REQUIRES_NEW)` gebeurt dat bij commit, ná de try/catch). Fix: `save()` →
  `saveAndFlush()` op beide insert-paden, zodat de violation synchroon binnen de try optreedt.
- **Root cause 2:** `ClientProxy.getClient(dispatch)` werkt alleen voor WSDL-gegenereerde
  JDK-proxy-clients; onze WSDL-loze `Dispatch` (via `service.createDispatch()`) is een concrete
  `DispatchImpl`-klasse, geen proxy → altijd `"not a proxy instance"`. Voor timeouts cosmetisch
  (fallback werkte), voor mTLS fataal (geen fallback voor TLS-trust-materiaal) — blokkeerde elke
  echte HTTPS-verzending.
- [x] `OutboundSoapClient.getCxfClient(dispatch)` (NIEUW) – directe cast naar
  `org.apache.cxf.jaxws.DispatchImpl` i.p.v. `ClientProxy.getClient()`, gebruikt in zowel
  `configureTimeouts()` als `configureMtls()`
- **Testing_agent verificatie (geslaagd):** `mvn -am compile` BUILD SUCCESS; 47/47 surefire-tests
  groen (1 test aangepast: mock-target van `save`→`saveAndFlush`). Geen Docker/echte HTTPS-
  testserver in sandbox — gebruiker bevestigt zelf in eigen K8s-omgeving dat de compliance-ping
  nu doorkomt.
- **Gebruikerskeuze (september 2026):** URL Mapping (CPA endpoint-override voor Logius-
  certificering) expliciet AFGEWEZEN — "niet nodig, heb alles onder controle met hosts en certs".
  Van de backlog verwijderd.
- **Gebruikerskeuze (september 2026):** Keystore Secret-volume Helm-fix expliciet AFGEWEZEN —
  "niet nodig, deploy is geregeld". Van de backlog verwijderd.
- **Gebruikerskeuze (september 2026):** Duplicaat-metriek (Micrometer-counter voor IN/OUT
  messageId-botsing) expliciet AFGEWEZEN. Van de backlog verwijderd.

### Bugfix: Status@value/PartyId@type/Endpoint@uri niet namespace-agnostisch (voltooid – september 2026)
- Zelfde bugpatroon als de eerdere `partyName`/`cpaId`-fix: `statusEl.getAttribute('value')`,
  `partyIdEl.getAttribute('type')` en `endpointEl.getAttribute('uri')` zochten de attribuutnaam
  letterlijk zonder prefix — leverde `null`/leeg op bij een geprefixed CPA-document
  (bv. `tp:value`, `tp:type`, `tp:uri`).
- [x] Alle 3 hergebruiken nu de bestaande `getLenientAttribute()`-helper (geen nieuwe logica).
- **Zelf getest:** JS-syntax gevalideerd via `node --check` op het geëxtraheerde script-blok — OK.
  Geen live browsertest mogelijk (geen draaiende Java-service in deze sandbox, bekende restrictie).

### Feature: ebMS Reliable Messaging – Async ACKs & Duplicaatonderdrukking (voltooid – september 2026)
- **Aanleiding:** gebruiker vroeg een analyse; correctie op eigen aanname via web-onderzoek naar
  de Digikoppeling Koppelvlakstandaard ebMS2 v3.3+: **async is de default** (CPA
  `MessagingCharacteristics/@syncReplyMode="none"`), sync (`mshSignalsOnly`) is de bilateraal
  afgesproken uitzondering. Gebruikers compliance-CPA heeft `syncReplyMode="none"` → async ACK
  is voor die partner verplicht.
- **Gebruikerskeuzes:** `syncReplyMode` CPA-gedreven parsen (geen config-vlag); duplicaatonder-
  drukking-met-hergebruikte-respons in dezelfde beurt meenemen; ACK-signing (`AckRequested.
  signed=true`) bewust NIET meegenomen — apart backlog-item.
- [x] `cpa_delivery_channel.sync_reply_mode` (NIEUW, `V2__add_sync_reply_mode.sql`) — geparsed
  door `CpaPartyXmlParser` uit `DocExchange/MessagingCharacteristics/@syncReplyMode`
  (namespace-agnostisch via bestaande `getLenientAttribute`); `DeliveryChannelDto`/`CpaService`
  uitgebreid.
- [x] `AsyncConfig` (NIEUW) — `@EnableAsync` + begrensde `ackTaskExecutor` (core=2 max=5 queue=50,
  i.p.v. Springs onbegrensde default).
- [x] `AckSendingService.sendAsyncAck()` (NIEUW) — bouwt de ACK via `SoapHelper.createAck()`,
  zoekt het kanaal van de ORIGINELE VERZENDER op (reverse lookup: `getDeliveryChannel(cpaId,
  fromPartyId)`) en verstuurt via de bestaande `OutboundSoapClient`. Fire-and-forget: een
  mislukking wordt gelogd, niet doorgegooid (partner's eigen RM-retry triggert een nieuwe poging).
- [x] `OrchestratorService.buildInboundResponse()`/`isAsyncReplyMode()` (NIEUW) — bij
  `syncReplyMode="none"` + `AckRequested`: lege synchrone HTTP-respons + async ACK op de
  achtergrond. Fail-safe: bij een onbekend/onbereikbaar kanaal (o.a. alle bestaande test-CPA's
  zonder dit attribuut) blijft het bestaande synchrone gedrag intact.
- [x] Duplicaatonderdrukking (Gap 1): `DuplicateMessageException` wordt nu binnen
  `processInboundMessage()` afgevangen en retourneert via `buildInboundResponse()` hetzelfde
  soort antwoord als de eerste keer (regeneratie), i.p.v. een `DuplicateElimination`-foutmelding —
  spec-conform (ebXML MSG v2.0 §7.4). Bij async-mode triggert een duplicaat een NIEUWE
  ACK-verzendpoging. `EbmsMessageProvider`'s dode catch-blok verwijderd.
- **Bewust buiten scope:** ACK-signing (`AckRequested.signed=true` via crypto-service) — apart
  backlog-item.
- **Testing_agent verificatie (geslaagd):** 25 nieuwe unit-tests; 107/107 cpa-service + 62/62
  ebms-orchestrator groen; compilatie OK voor alle 4 modules. Geen live Digikoppeling-endpoint in
  sandbox — alleen mock-niveau bewijs van de call-chain (bevestigd correct, incl. reverse lookup
  en fail-safe-tak).

> **Actueel overzicht van alle open punten:** zie [`ebms-adapter/ROADMAP.md`](../ebms-adapter/ROADMAP.md). De secties hieronder blijven als historie en onderbouwing.

### P0 – Fase 4: auditor-service (GEPARKEERD IN BACKLOG)
- **Discussie (augustus 2026):** gebruiker wil niet noodzakelijk een eigen microservice bouwen
  om `ebms.audit.events` (queue bestaat al, zie `RabbitMqConfig.QUEUE_AUDIT`, gepubliceerd door
  orchestrator + crypto-service, nog geen consumer) te persisteren. Besproken alternatieven:
  1. `@RabbitListener` of Camel-route binnen bestaande `ebms-orchestrator` → nieuwe `audit_event`
     tabel in `postgres-orch` (geen nieuwe service/poort/DB).
  2. Logstash met `rabbitmq` input-plugin als brug queue → ELK (Filebeat kan dit NIET, Filebeat's
     RabbitMQ-module parsed alleen RabbitMQ's eigen server-logbestanden, niet AMQP-queue-inhoud).
  3. **Aanbevolen, laagste moeite:** gestructureerde JSON audit-logregel (met tag/veld
     `event_type=AUDIT`) loggen op de 5 `publishAudit()` call-sites in `OrchestratorService`/
     `OutboundMessageService`/crypto-service, naast de queue-publish. Gebruiker heeft Filebeat al
     aan ELK gekoppeld – die pikt dit automatisch op via het bestaande log-pad, geen nieuwe infra.
  - **Status: geparkeerd in backlog, geen implementatie nu.** Onderstaande scope (losse
    microservice) blijft staan als optie voor later, maar optie 3 hierboven heeft de voorkeur
    zodra dit weer wordt opgepakt.
- [ ] Aparte Spring Boot microservice op poort 8083 voor append-only audit-events
- [ ] Verwerkt `AuditEvent` AMQP-berichten van orchestrator en crypto-service
- [ ] PostgreSQL-schema met `audit_event` tabel
- [ ] REST API voor querying van audit-events

### P1 – Fase 5: Ingress Proxy + mTLS
- [ ] Nginx/HAProxy als mTLS-offloader
- [ ] OIN-header injectie (X-Forwarded-Client-OIN) vanuit client-certificaat
- [ ] Kubernetes NetworkPolicy-configuratie

### P1 – Live connectiviteitscheck hardening (GEPARKEERD IN BACKLOG)
- **Architectuurkeuze (september 2026):** authenticatie en autorisatie voor `/admin`,
  `/api/admin` en `/api/cpa` op ingressniveau implementeren. Geen applicatiespecifieke
  authenticatiemethode afdwingen in de orchestrator.
- **Kanaalkeuze:** de huidige lookup op CPA + partner gebruikt het eerste afleveringskanaal. Dit is
  acceptabel zolang kanalen voor dezelfde partner dezelfde host gebruiken. Later waarschuwing of
  verplichte `channelId` toevoegen wanneer meerdere unieke hosts worden gedetecteerd.
- [x] `fromPartyId` server-side tegen de CPA valideren of vanuit de CPA afleiden; niet uitsluitend
  vertrouwen op de requestbody van de admin-UI. (Gereed: `OwnIdentityService.rejectionReasonForSender` in
  `ConnectivityPingController`; getest in `OwnIdentityServiceTest`.)
- [ ] Alleen Ping toestaan voor een actieve en niet-verlopen CPA, tenzij beheer expliciet ook
  geschorste CPA's moet kunnen testen.
- [ ] Pong volledig correleren: naast Service/Action/RefToMessageId ook CPA ID, Conversation ID en
  omgedraaide From/To-partijen controleren.
- [ ] Certificaatselectie voor mTLS onderscheiden van XML-signing/encryptiecertificaten en het
  lokale clientcertificaat/alias expliciet bepalen.
- [ ] SSRF-beperking voor CPA-endpoints toevoegen (minimaal loopback, link-local en cloud metadata
  blokkeren), onafhankelijk van ingress-authenticatie.
- [ ] Dedicated korte Ping-timeouts, audit/metrics en behoud van de werkelijke partner-HTTP-status
  toevoegen. Documenteren dat Ping alleen mTLS + ebMS Ping/Pong bewijst, niet signing, encryptie,
  Reliable Messaging of zakelijke servicebindingen.

### P1 – Server-side ConversationId-filter voor message-monitor (GEPARKEERD IN BACKLOG)
- **Aanleiding (september 2026):** de statische adminmonitor zoekt nu client-side in alleen de
  eerste geladen pagina. Daardoor kunnen gerelateerde functionele berichten buiten de geladen set
  ontbreken.
- [ ] Voeg `conversationId` als optionele parameter toe aan `GET /api/admin/messages`, met
  gepagineerde repository-query op de bestaande index `conversation_id`.
- [ ] Laat de admin-UI bij een Conversation ID-zoekterm deze API-filter gebruiken; behoud de
  huidige client-side filtering voor Message ID en Party ID.

### P2 – Fase 6: Productie-klaar
- [ ] Kubernetes manifesten (Deployment, Service, Ingress, NetworkPolicy)
- [ ] Prometheus/Grafana monitoring dashboards
- [ ] WSDL-generatie voor het SOAP-endpoint
- [ ] SOAP MTOM-attachment verwerking
- [x] ACK-ontvangst verwerking (inkomende Acknowledgment berichten) – gedekt door `e2e/run_e2e.py` (geldige ACK -> DELIVERED, ACK's van vreemde partijen genegeerd)

### P2 – Code review remainder (geparkeerd – 1 oktober 2026)
- [ ] Productiesecrets volledig uit defaults en repositoryvoorbeelden verwijderen;
  productie alleen via Vault/Kubernetes Secrets laten configureren en placeholderwaarden
  in CI blokkeren.
- [ ] Actuator-healthdetails en environment/info-exposure beperken tot interne probes of een
  afgeschermde managementroute.
- [ ] Kubernetes NetworkPolicies toevoegen voor east-west-isolatie, met name voor crypto-service,
  CPA-service, PostgreSQL en RabbitMQ.
- [ ] Crashvenster na succesvolle RabbitMQ-publicatie maar vóór `DELIVERED` oplossen of expliciet
  operationaliseren; downstream-consumers moeten tot die tijd idempotent op `messageId` zijn.

---

## Digikoppeling Profielen
| Profiel    | RM  | Sign | Enc |
|------------|-----|------|-----|
| osb-be     | Nee | Nee  | Nee |
| osb-rm     | Ja  | Nee  | Nee |
| osb-be-s   | Nee | Ja   | Nee |
| osb-rm-s   | Ja  | Ja   | Nee |
| osb-be-e   | Nee | Ja   | Ja  |
| osb-rm-e   | Ja  | Ja   | Ja  |

## Inbound routering per service (december 2026)
- [x] Per CPA-service een durable queue `ebms.inbound.svc.<service>` + DLQ `ebms.inbound.dlq.svc.<service>`,
  runtime aangemaakt bij het eerste bericht (`InboundQueueRegistry`); geen handmatige queue-config.
  De BO-app consumeert de queue(s) van zijn service(s); queue ontbreekt nooit vóór publicatie, dus geen dataverlies.
- [x] `InboundRoutingService.validate()`: eb:To moet een eigen OIN zijn (keystore-identiteit, overgeslagen als
  die onbekend is) en service/action moeten een CanReceive-route in de CPA zijn (anders `ValueNotRecognized`);
  CPA-route met `signatureRequired` weigert ongetekende berichten. Vereist voor queue-aanmaak (anders kan een
  partner onbeperkt queues laten aanmaken). Uitschakelbaar via `ebms.inbound.enforce-*`.
- [x] Publicatie met `mandatory` + publisher-confirm; ACK naar de partner pas na broker-confirm (nack/return/timeout
  = `TEMPORARY_FAILURE`). Optioneel `ebms.inbound.queue-max-length-bytes` voor backpressure (`reject-publish`).
- [x] ebMS-systeemberichten (Pong, MessageError) worden nooit naar een BO-queue gepubliceerd: status `PROCESSED`.
- [x] `ebms_message.target_queue` (Flyway V7). Oude queue `ebms.inbound.messages` is niet meer gebonden.
- Niet gedaan (bewust): gated ACK (ACK pas na verwerking door de BO-app), eager queue-declaratie bij CPA-wijziging.
- Niet geverifieerd tegen een echte broker: confirm/return-gedrag (Docker/Testcontainers niet beschikbaar in sandbox).

## Referenties
- [Digikoppeling Koppelvlakstandaard ebMS2 v3.3.2](https://www.logius.nl/diensten/digikoppeling)
- [OASIS ebXML Messaging Services v2.0](https://www.oasis-open.org/standards#ebxmlmsg)
- [Apache CXF 4.x](https://cxf.apache.org/)
- [Apache Santuario](https://santuario.apache.org/)

## Multipart (ebMS2 bijlagen) – ongetekend (december 2026)
- [x] Uitgaand: `EbmsOutboundMessage.attachments[{contentType, ref, contentId?, sha256?, size?}]`; bytes uit de payload-store (`ebms.payload.store-path`, max `ebms.payload.max-bytes`), verzonden als `multipart/related` met `eb:Manifest` (Body, alleen `cid:`), root `text/xml; charset=UTF-8`, binair zonder Content-Transfer-Encoding, `SOAPAction "ebXML"` (spec: Logius Digikoppeling ebMS2, 5.1.10/5.1.11/5.11).
- [x] Inkomend: `RawPayloadCaptureInterceptor` parseert multipart (root-XML apart), manifest en MIME-delen moeten 1-op-1 overeenkomen (`MimeProblem`), bijlagen naar de payload-store, metadata in `EbmsInboundMessage.attachments` en tabel `ebms_attachment` (V8).
- [x] Retry neemt de geregistreerde bijlagen mee. Padtraversal in `ref` wordt geweigerd.
- [x] Uitgaand met ondertekend profiel: zie sectie "Ondertekende bijlagen" hieronder.
- [ ] Inkomend ondertekend met bijlage (`NotSupported`) en bijlagen bij versleutelde profielen (`ATTACHMENTS_NOT_SUPPORTED`): `verify` moet de `cid:`-references met opgeslagen bytes kunnen oplossen; ACK met `ds:Reference` nog te bouwen.
- Te verifiëren in de OASIS ebMS 2.0-spec: foutcode voor een onoplosbare cid (nu `MimeProblem`), `start`/`type`-parameters.

## Payload-API (upload/download) – december 2026
- [x] `POST /api/payloads`: ruwe bytes (geen multipart/base64), `Content-Type` van de aanroeper, optioneel `X-Filename`. Wordt naar schijf gestreamd (64 KB-blokken); grootte en SHA-256 worden onderweg bepaald. Antwoord `201 {ref, contentType, size, sha256, fileName}`; `400` bij lege body, `413` boven `ebms.payload.max-bytes` (25 MB). Een afgebroken stream laat geen restbestand achter.
- [x] `GET /api/payloads?ref=...`: streamt de bytes (`application/octet-stream`, `Content-Length`). `ref` is een queryparameter omdat refs een `/` bevatten. Zelfde controle als bij verzenden (binnen de store, geen symlink-ontsnapping); onbekend of ontsnappend = `404`.
- [x] `PayloadStore.store(folder, name, InputStream)` en `open(ref)` (streaming) naast `read`/`write`. De BO hoeft geen volume te delen met de orchestrator.
- [x] Scripts: `e2e/bult_demo.sh <bestand> [content-type]` (upload, publish, status; `FILE_NAME=` voor de herkenbare naam) en `e2e/bult_download.sh <ref> <uit> [sha256]`.
- Geverifieerd met de echte jars: upload/download van 3 MB en 5 MB identiek (cmp en SHA-256), foute SHA-256 geeft exit 1, onbekende ref en traversal geven 404.
- **Opslagkeuze (nog open):** de store is nog niet uitgekristalliseerd; `PayloadStore` is een interface zodat een blob/S3-variant later een aparte implementatie kan zijn. Voor nu `${java.io.tmpdir}/ebms-payloads` in de pod; bestanden zijn weg bij het opnieuw aanmaken van de pod. **Aandachtspunt:** de Helm-chart staat op 2 replica's (HPA 2–5), waarbij een upload op de ene pod niet leesbaar is voor de andere; tot er een gedeelde opslag is, draait de orchestrator met één replica. De chart is bewust niet aangepast.
- Nog open: opschoning/bewaartermijn, streamen bij verzenden (nu volledig in geheugen tot 25 MB), authenticatie (via ingress).

## Ondertekende bijlagen (uitgaand) – december 2026
- Achtergrond (capture Digipoort): één `ds:Signature` met twee `ds:Reference`s: `URI=""` (envelop, enveloped-signature + XPath + c14n) en `URI="cid:<id>"` zonder transforms met een `DigestValue` over de ruwe bytes van het MIME-deel. Nagerekend: SHA-256 over het tweede MIME-deel gelijk aan de `DigestValue`. `ref` en `size` worden niet ondertekend.
- [x] Orchestrator stuurt per bijlage `{contentId, digestValue}` (base64-SHA-256, afgeleid van de eigen berekende hex) naar de crypto-service; de bytes gaan nooit naar de crypto-service.
- [x] `SignRequest.attachmentDigests` (optioneel); `XmlSigningService.sign(..., attachmentDigests)` voegt per bijlage een `cid:`-reference toe en ondertekent `SignedInfo` met de meegegeven digests (Santuario zou anders zelf willen dereferencen). Zonder bijlagen is het pad ongewijzigd. Alleen SHA-256; anders een duidelijke fout.
- [x] `OutboundMessageService`: bijlage + ondertekend profiel is toegestaan; bijlage + versleuteld profiel blijft `ATTACHMENTS_NOT_SUPPORTED`.
- Getest: unit-test met `checkSignatureValue` (geldig met de echte bytes, ongeldig met andere bytes), integratietest (digest per Content-ID, partner krijgt identieke bytes).
- Niet gedaan: inkomend ondertekend met bijlage (nog `NotSupported`); niet getest met de echte crypto-service-keystore of een echte ILT-ontvanger.

## Bestandsnamen van bijlagen – december 2026
- Aanleiding: in de UI en verwerking moeten herkenbare namen zichtbaar zijn. Bij Digipoort staat de naam niet in de MIME-headers maar in de payload (`<berichtInhoud><bestandsnaam>18014093-20261207155114.xbrl</bestandsnaam>` in `afleverRequest`); het `.xbrl`-bestand zelf zit als base64 in `<inhoud>`.
- [x] Flyway `V9__add_attachment_file_name.sql`: nullable kolom `ebms_attachment.file_name` (V8 ongewijzigd).
- [x] Bron van de naam, in volgorde: `fileName` uit de BO (`attachments[]`) of `X-Filename` bij de upload; `Content-Disposition: filename` of `name` in het `Content-Type` (inkomend); terugval op `<bestandsnaam>` in een XML-payload (`AttachmentNames.fromXmlPayload`, stopt bij het eerste element, DTD/entities uit). Zonder naam blijft het veld leeg.
- [x] `AttachmentNames.sanitize`: paden en stuurtekens eraf, max 255 tekens. De naam is alleen informatief en wordt nooit als pad gebruikt; op schijf blijft `inbound_<id>/<index>-<sha12>` of `upload/<uuid>`.
- [x] `GET /api/admin/messages/{messageId}/attachments`; `PayloadAttachment.fileName` ook in het AMQP-bericht; sectie "Bijlagen" in de detailweergave van het dashboard (naam, type, grootte, korte SHA-256, downloadlink).
- Bewust niet gedaan: `Content-Disposition` op de uitgaande MIME-delen (het ebMS-bericht blijft gelijk aan de Digipoort-capture).
- Geverifieerd met de echte jars: afleverRequest van 2,9 MB, naam afgeleid uit de XML, zichtbaar in de admin-API en in `ebms_attachment`; inkomend multipart met dezelfde naam; download identiek. Het dashboard is niet in een browser bekeken.

