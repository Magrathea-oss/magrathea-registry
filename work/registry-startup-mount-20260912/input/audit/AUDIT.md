# Audit architetturale e funzionale — Magrathea Registry

Data locale: 2026-09-12. Revisione: `a67e0b02fa0366e7506e8d9c5d262265c09ad362`.
Repository: `/home/paperboy/workspace/projects/magrathea/registry`.
Audit senza modifiche a sorgenti, profili versionati, feature o documentazione del repository. Worktree pulito prima/dopo. Nessun commit.

## Verdetto

**L'obiettivo di un registry con kernel agnostico e protocolli dichiarativi ha senso; l'implementazione attuale non realizza ancora quell'obiettivo e contiene difetti funzionali riprodotti.** Non è solo una questione terminologica. Esistono un nucleo di storage riutilizzabile e una separazione a moduli utile, ma il pilot V2 ha aggiunto un protocollo codificato in Java, non un motore di protocolli configurabile dai profili.

Le precedenti affermazioni di pieno agnosticismo, validazione del macro-gruppo tramite un push/pull e correttezza dell'echo di Accept erano troppo forti. Un nome Java neutro non rende neutra una semantica hardcoded. Il successo di un percorso nominale non dimostra isolamento, riavvio, aggiornamento o conformità del protocollo.

## Metodo e limiti

- Lettura diretta di ADR, baseline, ARC42 rilevante, matrice, profili, codice e runner/glue.
- RefactorKit scan/symbols; references su RepositoryMountService (candidati lessicali), confermati leggendo wiring e chiamanti. Nessuna refactor applicata.
- `JAVA_HOME=/usr/lib/jvm/java-21-openjdk PATH=/usr/lib/jvm/java-21-openjdk/bin:$PATH mvn -B -o clean verify` — **exit 0**.
- Risultati Surefire: **10 esempi javaspec passati; 16 scenari Cucumber scoperti, 14 passati e 2 saltati**. 35 scenari totali nei file feature, di cui 21 `@not-implemented`. Solo tre feature hanno runner; nessun runner/glue V2.
- Eseguibile reale avviato solo su loopback, porta effimera, dati sotto questa directory temporanea. Arresto per PID di proprietà dell'audit, non con pkill generale.
- Docker 29.7.2, immagine locale reale Alpine 3.24.1, manifest `sha256:79ff19e9084a00eece421b2523fb93e22d730e2c0e525905de047e848e56d95f`. Nessun download upstream. Solo tag temporaneo dell'audit creato/rimosso; tag originali conservati.
- Push riuscito; pull per tag riuscito con blob già presenti nella cache locale. **Non è una prova di cold pull completo.** Pull per digest fallito sullo stesso artifact con client reale.
- Sonde HTTP diagnostiche su configurazione, isolamento, contenuto, riavvio. Non sono una nuova suite BDD, né una certificazione di protocollo, né evidenza RED/GREEN per un dataset.
- Per mounting/alias: copia dell'eseguibile in `/tmp`, aggiungendo esclusivamente cinque YAML. Verificato byte-per-byte che nessuna entry preesistente nell'archivio sia cambiata. Due istanze hosted ereditano lo stesso profilo `docker-hosted`; altri YAML provano ID duplicati e proxy senza dipendenze.
- Non eseguiti fault injection di power loss, benchmark, stress di memoria, verifica completa degli altri client, cold-client pull, prova esaustiva di concorrenza/corruzione. I rischi relativi sono distinti dai difetti riprodotti.

## Criticità

### A1 — Alta, actionable: i profili non descrivono il protocollo

Fonti:
- `registry-repository-application/src/main/java/dev/magrathea/registry/repositoryapplication/ProtocolBehavior.java:13`.
- `registry-infrastructure/src/main/java/dev/magrathea/registry/infrastructure/SnakeYamlProfileParser.java:130-142`.
- `registry-api-adapter/src/main/java/dev/magrathea/registry/api/adapter/RegistryV2Controller.java:27-38,46-73,80-160,185-218`.
- `registry-application/src/main/java/dev/magrathea/registry/application/RegistryV2Service.java:40,246-267`.

ProtocolBehavior contiene soltanto checksumSidecarSuffix e metadataSuffix. Non contiene route, metodi, binding dei parametri, header, content type, formati documentali, capacità o state machine. I profili hosted attuali hanno la stessa coppia di suffissi; cambiano essenzialmente ID/ereditarietà.

V2 ha `/v2/`, `blobs/uploads`, `manifests`, `tags/list`, header `Docker-*`, versione e layout scritti in Java. Il servizio verifica soltanto Hosted, non seleziona comportamento dal profilo. Sonda: `POST /v2/npm-releases/audit/blobs/uploads/` restituisce **202**, nonostante nessun profilo dichiari quell'operazione. Esporre un protocollo a un repository con nome differente non è di per sé illecito per un kernel agnostico; il difetto è che questa scelta non è governata dal profilo.

Una configurazione YAML valida con `protocol.routes` e `protocol.content-type` aggiuntivi è accettata con **200**, ma quei campi sono ignorati dal parser. È particolarmente rischioso per un sistema che promette comportamento governato dalla configurazione.

Anche il servizio HostedArtifact è solo parzialmente parametrico: i suffissi sono configurabili, mentre generazione obbligatoria di sidecar e metadata, formato JSON e relativi media type sono selezioni globali nel wiring/controller (`HostedArtifactService.java:72-114`; `HostedArtifactController.java:55,95-114`; `RegistryCompositionRoot.java:66-73,101-108`).

### A2 — Alta, actionable: i media type sono falsificabili per errore di negoziazione

Fonti: `RegistryV2Controller.java:60-65,167-182` e `RegistryV2Service.java:166-177` (negli stessi path sopra).

Il manifest PUT non conserva il Content-Type. La GET restituisce il primo media type di Accept, a prescindere dai byte e ignorando `q=0`.

Riproduzioni sul manifest reale:
- `Accept: application/vnd.oci.image.manifest.v1+json` → 200 con quel tipo;
- `Accept: text/plain` → **200, Content-Type: text/plain, stessi byte JSON**;
- `Accept: text/plain;q=0, application/vnd.oci.image.manifest.v1+json;q=1` → ancora text/plain.

Accept esprime preferenze/compatibilità del client, non il formato del documento. Occorre una regola di profilo per le rappresentazioni supportate e una registrazione/validazione della rappresentazione effettiva. La negoziazione deve scegliere una rappresentazione esistente e ammessa (o rifiutare); non rietichettare arbitrariamente i byte. Per i blob octet-stream può essere corretto: non serve inventare media type specifici di layer/config se il protocollo non li richiede.

### A3 — Alta, actionable: isolamento delle upload session non garantito

Fonti: `RegistryV2Controller.java:98-105,114-125`; `RegistryV2Service.java:85-86,105-120`.

PATCH e PUT estraggono il repository dal path ma al servizio passano solo l'upload ID. Il servizio usa il repository registrato nella sessione, senza confrontarlo con quello richiesto.

Sonda:
1. POST apre una sessione sotto `/v2/docker-releases/source/...` (A).
2. Lo stesso ID viene usato nel PUT sotto `/v2/oci-releases/other/...` (B).
3. Risposta **201**; il contenuto viene pubblicato in **A**.
4. GET da A → 200, byte esatti; GET da B → 404.

È un difetto di associazione richiesta/destinazione e isolamento logico anche senza autenticazione. Non si sostiene di aver dimostrato un bypass di autorizzazioni, che nel MVP sono esplicitamente assenti.

### A4 — Alta, actionable: mounting di produzione diverso da quello validato

Fonti:
- `bootstrap-application/src/main/java/dev/magrathea/registry/bootstrap/BundledRepositoryComposer.java:62-90,97-108`.
- `registry-application/src/main/java/dev/magrathea/registry/application/RepositoryRegistry.java:20-26`.
- `registry-application/src/main/java/dev/magrathea/registry/application/RepositoryMountService.java:43-60`.
- `acceptance-tests/src/test/java/dev/magrathea/registry/acceptance/RepositoryMountingSteps.java:76`.

I test usano RepositoryMountService, che controlla le dipendenze proxy e gli ID duplicati. L'avvio costruisce direttamente RepositoryRegistry, che fa `Map.put` e sovrascrive i duplicati.

Nella copia dell'eseguibile con soli YAML aggiunti, l'app parte con:
- due istanze hosted dello stesso profilo;
- due documenti con lo stesso repository ID;
- un proxy privo di upstream/cache.

Il log dichiara Mounted 30 e include due volte `audit-collision`; nessun rifiuto di startup. L'ID proxy è presente nel registry: una richiesta lo risolve e fallisce per UnsupportedRepositoryKind, non per assenza di mount. La promessa di rifiuto dei duplicati/dipendenze mancanti non vale sul percorso di avvio.

Inoltre `native-path` non controlla il routing HTTP: è conservato nel DTO/log, ma i controller risolvono per ID. Due profili con ID `audit-one`/`audit-two`, native-path `public-one`/`public-two`, entrambi ereditari di docker-hosted:
- POST usando gli ID → 202 per entrambi;
- POST usando i native-path dichiarati → 500 RepositoryNotFound.

Conclusione multi-repository: il caso nominale con ID distinti è possibile, ma non esiste ancora il binding configurabile promesso e non è corretto affermare che il multi-repository sia validato integralmente.

`POST /profiles/compile` compila e restituisce un DTO; non monta/persiste il repository. Sonde: compilazione audit-instance → 200/mountable true; PUT sul nuovo ID → 404. Non è un bug dell'endpoint di compilazione in sé, ma manca il percorso operativo di provisioning/mount per profili esterni; il bootstrap legge solo risorse classpath.

### A5 — Alta, actionable: lifecycle manifest/ref/tag incompleto

Fonti: `RegistryV2Service.java:47,166-218,226-240`; `registry-infrastructure/src/main/java/dev/magrathea/registry/infrastructure/FilesystemReferenceStore.java:182-206`.

Difetti riprodotti:
- Docker push reale per tag → exit 0.
- Docker pull per tag → exit 0 (cache locale dei blob).
- GET manifest per il digest restituito dal server → **404**.
- **Docker pull della stessa immagine per digest → exit 1, not found**.
- Pubblicare un manifest diverso su `latest` → **500** (ReferenceExistsException non tradotta). Il ref store permette solo create-if-absent/idempotenza, non aggiornamenti condizionali di riferimenti mutabili.
- Tag list prima del riavvio → `{"tags":["latest"]}`; dopo riavvio regolare → `{"tags":[]}`; il manifest `latest` rimane leggibile.

Il blob deve essere immutabile; non ne segue che ogni riferimento/tag/indice debba esserlo. Serve distinguere immutable content, reference versionata e proiezione ricostruibile. Una policy write-once del tag può essere una scelta esplicita di profilo, ma qui è un limite globale, non dichiarato, con risposta 500. La perdita riguarda la lista/proiezione dei tag, non i byte del manifest.

Ulteriori lacune visibili: HEAD manifest risponde senza digest/content type; risposta tag list senza name; GET blob senza content digest; manifest non validato né verificato contro un digest-ref dichiarato. Non sono tutte state provate con una suite di conformità indipendente.

### A6 — Alta, actionable: upload chunked scorretto e capacità non governata

Fonti: `RegistryV2Service.java:105-123`; `registry-application/src/main/java/dev/magrathea/registry/application/RegistryV2UploadSessionStore.java:27-38,50-70`; `bootstrap-application/src/main/resources/application.properties:4`.

Riproduzione: PATCH `first-`, PUT finale `last` con digest di `first-last` → **400 DIGEST_MISMATCH**. Il codice usa il body finale al posto dell'accumulo precedente. Riprova sulla sessione → unknown upload session: rimossa prima della verifica e del commit. Range dopo sei byte è `bytes=0-6`, con ultimo offset fuori di uno se interpretato come intervallo inclusivo.

Da lettura statica, non da stress test:
- interi payload caricati in byte[] in request, storage/read e sessione;
- copia di tutto l'accumulo a ogni PATCH, costo cumulativo quadratico;
- nessun TTL, limite globale sessioni o quota di memoria;
- ConcurrentHashMap non rende atomico il ciclo get-copy-put: due append possono perdere aggiornamenti; take concorrente con append può riinserire una sessione;
- limite decoder di 100MB globale, non streaming o backpressure end-to-end; non pone un tetto al totale dei chunk/sessioni.

Sessioni transienti sono ammesse dalla baseline; non sono una giustificazione per crescita illimitata o perdita di chunk. Non è stato deliberatamente provocato OOM o carico sul daemon utente.

### A7 — Medio-alta, actionable: compilazione troppo permissiva per essere il confine del sistema

Fonti: `ProfileCompilationService.java:55,77-106,110-142`; `SnakeYamlProfileParser.java:57-69,130-142`.

Riproduzioni HTTP tutte accettate con 200:
- due documenti con stesso ID;
- parent inesistente insieme a un parent valido;
- abstract incompleto con parent inesistente, dichiarato VALIDATED_ABSTRACT;
- ID `../audit-outside`;
- chiavi di protocollo sconosciute, ignorate.

Le regole di fusione ereditarietà scelgono il primo comportamento disponibile, senza diagnosi delle ambiguità. Manca verifica rigorosa dei binding/protocolli perché il modello non li rappresenta.

L'ID con `..` è inoltre usato dall'infrastruttura per comporre directory del repository, fuori dal controllo dei segmenti NativePath. È un problema di validazione/containment da correggere prima di aprire provisioning; questo audit **non** ha usato tale ID per scrivere fuori dal data directory e **non** dimostra un attacco HTTP remoto sul runtime attuale, che non monta i profili compilati.

### A8 — Media/alta per crescita e durabilità, actionable: persistence da irrobustire

Fonti: `FilesystemBlobStore.java:48-70,82-88`; `FilesystemReferenceStore.java:89,115,182-206,219-254,262-311`; `docs/adr/adr-002-cas-immutable-blobstore.md`.

Da lettura statica:
- ADR002 prevede fsync del file e directory; il codice scrive/muove/crea marker senza force/fsync. Atomicità di visibilità non equivale a durabilità dopo power loss. Non eseguita prova di interruzione alimentazione, quindi non dichiarato un caso di perdita già osservato.
- Ogni lookup/reference publication enumera e ordina tutte le sessioni committate del repository e può cercare il path attraverso tutte: degradazione con il numero di pubblicazioni. Nessun indice corrente/compattazione.
- Nessun controllo del contenuto su lettura/dedup per individuare blob corrotti; recovery ignora IOException. Matrice corruzione/recovery non validata.
- Layout effettivo `blobs/<hex>` diverso dal fan-out previsto dall'ADR.
- ATOMIC_MOVE senza REPLACE_EXISTING non garantisce da solo create-if-absent su ogni filesystem; la spiegazione nel commento è più forte del contratto Java.

Un database-free single-writer è fattibile; non elimina responsabilità di indicizzazione, revisioni, durabilità, recovery e concorrenza. Non serve introdurre un DB come prima risposta.

### A9 — Media, actionable/stale: qualità delle evidenze e documentazione

- `docs/compatibility-matrix-hosted-repositories.md` attribuisce al protocollo V2 @implemented-and-validated in modo più ampio delle prove disponibili. Altre sezioni dello stesso file affermano ancora l'assenza di /v2/ o che nessun client funzioni.
- `features/docker-registry-v2.feature` resta @not-implemented, senza runner. L'ID reale della feature è **REQ-OCI-001**, non REQ-CAS-V2 come riportato in commit/commenti.
- README/ADR/ARC42 conservano stati antecedenti; in particolare ARC42 ch4/ch5 descrive layer/moduli tecnici come bounded contexts distinti. Questa è una confusione modellistica: un layer non è automaticamente un contesto con un proprio modello e linguaggio.
- MavenHostedSteps esegue servizi/adapter direttamente con filesystem reale; non è una prova di protocollo Maven tramite client nativo. Il test del confine applicativo ha valore, ma non va promosso a compatibilità client completa.
- RepositoryMountingSteps non prova il wiring reale di startup, come dimostrato sopra.
- Il loader risorse in ProfileCompilationController fa getResourceAsStream/readAllBytes nel Mono.defer prima di chiamare il parser offloaded: possibile I/O classpath sul thread di request (`ProfileCompilationController.java:81-100`). Non eseguita una misura di thread/latency. L'offload del parser non copre questo accesso.

Documentation gaps: requisiti per routing/binding negoziazione/isolamento → **actionable**; matrice/README/ARC42 e riconciliazione ID/stati → **stale**; conformance dei protocolli non testati → **unknown**; autenticazione/TLS/HA → **out-of-scope per baseline**, non regressioni imputate all'audit. La verifica delle firme è esplicitamente differita in ARC42 ch11: non si afferma che i profili siano verificati solo perché descritti come signed.

## Cosa conservare

- Distinzione Hosted/Proxy/Group separata dalla tecnologia, senza enum Docker/Maven ecc.
- Separazione dominio puro / porte / application / adapter / bootstrap: il dominio attuale non importa Reactor, Spring o filesystem.
- CAS, digest calcolato dal registry, riferimento per repository, separazione contenuto/nome.
- Profilo astratto vs concreto e compilazione separata dal mounting.
- Uso di librerie YAML/JSON dietro adapter e offload delle operazioni filesystem (con limiti già citati).
- Test BDD esistenti su comportamenti limitati: non sono inutili, ma insufficienti a certificare protocollo/wiring.

## Progettazione consigliata (non implementata da questo audit)

Separare tre assi:

1. **Repository instance / policy**: ID interno, Hosted/Proxy/Group, binding pubblico, upstream/cache/membri, policy di mutabilità e limiti.
2. **Protocol profile**: route+metodo+binding variabili, mapping a operazioni generiche, rappresentazioni/formati, regole di negoziazione, header/status/errori, eventuali workflow di upload/pubblicazione.
3. **Kernel di capacità riusabili**: storage immutabile, riferimenti con expected revision/CAS, sessioni correttamente scoped, pubblicazione atomica, lookup e proiezioni persistenti/ricostruibili.

Un controller/router generico è necessario, ma insufficiente senza compilatore e dispatcher: profili validati → tabella di route non ambigua → richiesta risolta a repository+operazione+rappresentazione → servizio → risposta conforme. Nessuna regola `if profile == docker` e nessun path/valore di media type per tecnologia nel Java.

Il profilo astratto definisce il comportamento; il concreto lo seleziona e parametrizza il binding senza sostituire arbitrariamente regole, coerentemente con la baseline. Cambiare questa distinzione richiederebbe una decisione esplicita.

Il compilatore deve rifiutare unknown fields/capacità, ID/parent/binding invalidi e collisioni; startup e provisioning devono usare **lo stesso** servizio di mount. Pubblicazione dell'insieme compilato atomica: non applicare mezze configurazioni.

Content-Type: tipi ammessi/regole nel profilo; tipo effettivo conservato o derivato tramite codec validato per il documento; Accept usato per negoziare compatibilità, non per nominare i byte. Codec standard e trasformazioni dichiarative vanno supportati realmente dal motore: scrivere YAML non introduce capacità che il motore non possiede.

### Due hosted dello stesso protocollo

Due ID interni e due binding pubblici disgiunti possono condividere lo stesso profilo astratto. Su stesso host/porta, un esempio client è `registry.example/releases/team/app:1` vs `registry.example/staging/team/app:1`, risolti rispettivamente a due repository interni. `releases` e `staging` sono parametri di mounting, non nomi hardcoded nel controller. Image namespace restante mantenuto separato.

Per Docker il client usa `/v2/` e il name può essere multisegmento: **non** è lo standard a dire che il primo segmento sia l'ID Magrathea. È una convenzione di routing che Magrathea può scegliere, rendere esplicita e configurare. Configurare sul server `/repository-X/v2/` non fa sì che il client Docker inizi a chiamarlo. Altre possibilità: virtual host o listener/porta, con configurazione/infrastruttura da implementare e testare. Ping condiviso e route sovrapposte devono avere regole esplicite, non first-wins.

Isolamento di sessioni/ref/proiezioni per repository e namespace deve rimanere valido anche se lo storage dei blob deduplica globalmente. CAS condiviso non implica namespace o permessi condivisi.

### Macro-gruppi

Usarli come famiglie di **capacità componibili**, non tre protocolli universali già dimostrati. CAS è utile anche sotto package versionati e repository di distribuzione; OCI può trasportare più tipi di artifact. Condividere un digest, alcuni endpoint o un HTTP verb non dimostra che workflow, indici, metadati, negoziazione e consistenza coincidano. Non basta una stringa `macro-type` o rinominare un controller specifico.

Un motore dichiarativo ha senso se il perimetro è finito e verificato. Garantire ogni protocollo futuro senza mai estendere il motore/codec sarebbe una promessa non fondata. Una nuova tecnologia già esprimibile dalle capacità deve richiedere solo un profilo; una capacità semantica realmente nuova richiede estensione esplicita e test, non una configurazione ignorata.

## Ordine ragionevole delle correzioni

1. Congelare le dichiarazioni di compatibilità generale, conservare queste riproduzioni; tradurre i casi in Story BDD sul runtime reale.
2. Definire binding/rappresentazioni/capacità del profilo e semantica refs/sessioni; correggere modello e criteri di accettazione prima di altri profili copia-incolla.
3. Unificare compilazione/mounting effettivo e rifiuto collisioni; isolare sessioni per repository/namespace.
4. Correggere media type, digest lookup, lifecycle tag/ref, upload chunked e gestione degli errori.
5. Introdurre streaming/quote e irrobustire store/recovery, mantenendo il gate di equivalenza prima di sostituire componenti esistenti.
6. Dimostrare due istanze dello stesso profilo e un secondo protocollo semanticamente differente senza cambiare il controller. Test reali, cache controllata, riavvio, mismatch, retry, collisioni, isolamento; matrice aggiornata per capacità effettivamente provata.

Non consiglio di buttare tutto o di proseguire con altri controller rinominati. Consiglio una correzione architetturale mirata prima di ampliare le tecnologie dichiarate.

## Evidenza conservata in questa directory

- `maven-clean-verify.log`: clean build Java 21 e risultati test.
- `runtime_probe.py`, `runtime-results.json`, `runtime-probe.log`: sonde sull'eseguibile originale ricostruito; identità SHA-256 jar e commit registrati nei risultati.
- `docker-push.log`, `docker-pull-by-tag-cached-blobs.log`, `docker-pull-by-digest.log`: risultati client reale.
- `real-manifest.json`: bytes effettivi del manifest.
- `app-before-restart.log`, `app-after-restart.log`: runtime originale su dati temporanei.
- `mount_probe.py`, `mount-results.json`, `mount-app.log`: prova della variante di configurazione, con hash archivi e verifica di immutabilità delle entry originali.
- `refactorkit-scan.txt`, `refactorkit-symbols.txt`, `protocol-literals.txt`: navigazione/ispezione statica, non conformance.

Dati temporanei e copia jar conservati qui per riproducibilità; nessun servizio dell'audit lasciato in esecuzione. Nessun tag o sorgente preesistente cancellato.
