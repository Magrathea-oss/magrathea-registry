# Compatibilità Matrice — Hosted Repository Profiles (Magrathea Registry)

> Matrice di compatibilità per accomunare i requisiti di ogni repository nella lista e
> verificarli contro le funzionalità già implementate nel registry (package-manager-agnostic).
> Il codice non nomina mai un package manager (Maven, Docker, Git LFS, ...); il tipo di
> repository (tecnologia) è definito **nel profilo YAML**, non nel codice. Il codice espone
> solo `repository-kind` (hosted/proxy/group) + un protocollo generico (checksum sidecar +
> metadata suffix) portato dal profilo.
>
> **⚠️ Livello di verifica:** questa matrice descrive la compatibilità **a livello di blob
> storage generico** (blob arbitrari indirizzati per digest + sidecar/metadata). **Non**
> descrive la compatibilità a livello di **protocollo reale** (endpoint/layout/headers che
> un client reale parla). Per il protocollo reale vedere la **sezione 6**, aggiornata
> incrementalmente con i test eseguiti usando **client reali e artefatti reali**.

## 1. Cosa implementa già il registry (requisiti già implementati)

| Funzionalità | Dove | Stato |
|---|---|---|
| `repository-kind: hosted` (kind, non tecnologia) | `RepositoryKind.Hosted` | ✅ implementato |
| Profilo `id` / `kind` (abstract/concrete) / `repository-kind` / `native-path` | `Profile` (domain) | ✅ implementato |
| `inherits` (concrete eredita abstract) | `ProfileDocument` | ✅ implementato |
| Protocollo generico: `checksum-sidecar-suffix` + `metadata-suffix` | `ProtocolBehavior` (portato dal profilo) | ✅ implementato |
| Compilazione: abstract → `VALIDATED_ABSTRACT`; concrete → `INSTANTIATED_REPOSITORY` | `ProfileCompilationService` | ✅ implementato |
| Storage artifact immutabile (blob, content-addressed CAS) sotto Native Path | `HostedArtifactService` + `FilesystemBlobStore`/`FilesystemReferenceStore` | ✅ implementato |
| Checksum sidecar + metadata generati (port adapter) | `ChecksumSidecarGenerator` / `AlevelMetadataGenerator` | ✅ implementato |
| Mounting: hosted/proxy/group; proxy richiede Upstream+Cache; duplicati rifiutati | `RepositoryMountService` + `ProxyMountPolicy` + `DuplicateMountException` | ✅ implementato (validato via Cucumber) |

**Punto chiave:** il registry è **technology-neutral**. Un artifact è un blob immutabile
sotto un Native Path arbitrario, con checksum sidecar + metadata. Il registry non sa e non
deve sapere se il blob è un `.jar`, un `.tgz`, un layer docker, un `.deb` — la tecnologia è
nel profilo (id, layout del native path, protocollo).

## 2. Matrice di compatibilità — 25 repository

> **Nota:** le sezioni 2-3 raggruppano per **livello blob storage** (utile per capire
> il modello generico). Per il **livello protocollo reale** e per la **spec comune
> per macro-gruppo** (con dettagli per tecnologia) vedere la **sezione 7**.

### Gruppo A — Content-addressed blob (immutabile, indirizzato per digest)

| Repository | Layout Native Path | Artifact | Addressing | Protocollo | Compatibile hosted? | Creabile ora? |
|---|---|---|---|---|---|---|
| **Docker** | `blobs/{digest}` / `manifests/{tag}` | layer/immagini (blob) | content-addressed (digest) | checksum sidecar (digest) + metadata | ✅ | ✅ |
| **OCI** | `blobs/{digest}` / `manifests/{tag}` | blob OCI | content-addressed (digest) | checksum sidecar (digest) + metadata | ✅ | ✅ |
| **Git LFS** | `{sha256[0:2]}/{sha256[2:4]}/{sha256[4:]}` | oggetti LFS | content-addressed (sha256) | checksum sidecar (sha256) + metadata | ✅ | ✅ |
| **Hugging Face** | `{org}/{model}/files/{path}` | modelli/safetensors/config (blob) | content-addressed (hash) | checksum sidecar + metadata | ✅ | ✅ |

**Requisiti comuni (Gruppo A):** blob immutabile indirizzato per contenuto (digest/hash);
checksum sidecar = identità del blob; metadata opzionale. **Il registry le copre già**: il
blob store è content-addressed CAS, il checksum sidecar è il digest, la metadata è separata.

### Gruppo B — Version-addressed package (tarball/artefatto per versione)

| Repository | Layout Native Path | Artifact | Addressing | Protocollo | Compatibile hosted? | Creabile ora? |
|---|---|---|---|---|---|---|
| **Maven** | `{group}/{artifact}/{version}/{artifact}-{version}.jar` + `.pom` + metadata | jar/pom/metadata | version-addressed (GAV) | checksum sidecar + metadata | ✅ | ✅ |
| **Gradle** | Maven-compatible GAV (`{group}/{artifact}/{version}/...`) | jar/pom/metadata | version-addressed (GAV) | checksum sidecar + metadata | ✅ | ✅ |
| **NPM** | `{package}/{version}/...` | tarball | version-addressed | checksum sidecar + metadata | ✅ | ✅ |
| **Cargo** | `{crate}/{version}/...` | `.crate` (tarball) | version-addressed | checksum sidecar + metadata | ✅ | ✅ |
| **CocoaPods** | `{pod}/{version}/...` | pod tarball | version-addressed | checksum sidecar + metadata | ✅ | ✅ |
| **Composer** | `{vendor}/{package}/...` | zip/dist | version-addressed | checksum sidecar + metadata | ✅ | ✅ |
| **Conan** | `{recipe}/{version}/...` | conan package | version-addressed | checksum sidecar + metadata | ✅ | ✅ |
| **Conda** | `{channel}/{subdir}/{package}/...` | `.conda`/`.tar.bz2` | version-addressed | checksum sidecar + metadata | ✅ | ✅ |
| **Helm Charts** | `charts/{chart}/{version}/...` | `.tgz` (chart) | version-addressed | checksum sidecar + metadata | ✅ | ✅ |
| **Pub/Flutter** | `{package}/{version}/...` | tarball | version-addressed | checksum sidecar + metadata | ✅ | ✅ |
| **PyPi** | `{package}/{version}/...` | wheel/sdist | version-addressed | checksum sidecar + metadata | ✅ | ✅ |
| **RubyGems** | `gems/{name}-{version}.gem` | `.gem` | version-addressed | checksum sidecar + metadata | ✅ | ✅ |
| **R (CRAN)** | `{package}/{version}/...` | tarball | version-addressed | checksum sidecar + metadata | ✅ | ✅ |
| **NuGet** | `{package}/{version}/{package}.{version}.nupkg` | `.nupkg` | version-addressed | checksum sidecar + metadata | ✅ | ✅ |
| **Go Modules** | `{module}/@v/{version}.info/.mod/.zip` | `.mod`/`.zip`/`.info` | version-addressed | checksum sidecar + metadata | ✅ | ✅ |

**Requisiti comuni (Gruppo B):** artefatto version-addressed (la versione è parte del Native
Path); il registry non deve interpretare il contenuto, solo immagazzinarlo come blob immutabile
con checksum sidecar + metadata. **Il registry le copre già**: il Native Path è arbitrario,
l'artefatto è un blob, la versione è nel path.

### Gruppo C — Distribution/ecosystem repo (struttura distribuzione)

| Repository | Layout Native Path | Artifact | Addressing | Protocollo | Compatibile hosted? | Creabile ora? |
|---|---|---|---|---|---|---|
| **Apt-Get** | `dists/{codename}/...` + `pool/{...}` | `.deb` | distribution | checksum sidecar + metadata | ✅ | ✅ |
| **Pacman** | `{repo}/os/{arch}/...` | `.pkg.tar.zst` | distribution | checksum sidecar + metadata | ✅ | ✅ |
| **Yum** | `{repo}/os/{arch}/...` | `.rpm` | distribution | checksum sidecar + metadata | ✅ | ✅ |
| **Ansible** | `{namespace}/{collection}/...` | collection tarball | ecosystem | checksum sidecar + metadata | ✅ | ✅ |
| **Terraform** | `{host}/{namespace}/{name}/{provider\|module}/{version}/...` | provider bin/module tarball | ecosystem | checksum sidecar + metadata | ✅ | ✅ |
| **P2 (Eclipse)** | `plugins/{...}` / `features/{...}` | p2 bundle | ecosystem | checksum sidecar + metadata | ✅ | ✅ |

**Requisiti comuni (Gruppo C):** struttura di distribuzione/ecosistema; il registry non
interpreta il layout, solo immagazzina blob immutabili sotto Native Path con checksum
sidecar + metadata. **Il registry le copre già.**

## 3. Requisiti comuni a TUTTI i 25 (accomunati)

| Requisito comune | Implementato? | Dove |
|---|---|---|
| **Hosted repository** (kind hosted, non tecnologia) | ✅ | `RepositoryKind.Hosted` |
| **Blob immutabile** (content-addressed CAS, no overwrite) | ✅ | `FilesystemBlobStore` (CREATE_NEW dedup) |
| **Native Path arbitrario** (il layout è tecnologia-specifico, nel profilo) | ✅ | `NativePath` + `HostedArtifactController` PUT/GET `{repo}/{*path}` |
| **Checksum sidecar** (digest come identità/verifica) | ✅ | `ChecksumSidecarGenerator` (`.sha256`) |
| **Metadata** (Registry-owned document) | ✅ | `AlevelMetadataGenerator` (`.metadata`) |
| **Profilo con protocollo** (suffix portati dal profilo YAML) | ✅ | `ProtocolBehavior` + `SnakeYamlProfileParser` |
| **Compilazione** abstract→validato, concrete→istanziato | ✅ | `ProfileCompilationService` |
| **Mounting** hosted (no upstream/cache) | ✅ | `RepositoryMountService` |

## 4. Gap: cosa manca nel CODICE per creare profili compatibili

> **⚠️ CORREZIONE (dai test con client reali, sezione 6):** il claim originario
> "nessuna funzionalità di codice manca per i profili hosted" è **valido solo a
> livello di blob storage generico**, NON a livello di protocollo reale. Il registry
> implementa un blob store generico (digest-addressed, checksum sidecar, metadata),
> ma **non implementa il protocollo di nessun package manager reale** (Docker Registry
> V2, PyPI simple API, NPM registry API, git smart HTTP, RubyGems index, Maven layout,
> ecc.). Perciò **nessun client reale funziona** (verificato: docker push, pip install,
> npm install, gem install, git-lfs push → tutti falliscono). Vedere sezione 6.

**A livello di blob storage generico** (`/repository/{repo}/{*path}`), il registro
è technology-neutral e il protocollo generico (checksum sidecar + metadata suffix)
copre tutti. Il tipo/tecnologia è nel profilo (id, layout Native Path, protocollo),
**non nel codice** — e il codice non deve aggiungere `repository-type` o kind per tecnologia.

**Cosa serve per "creare i profili" (non codice, solo profili YAML):**
- Per ogni tecnologia: un **profilo abstract** `{technology}-hosted` (kind abstract,
  repository-kind hosted, protocollo: checksum-sidecar-suffix + metadata-suffix) che
  definisce il **comportamento hosted** generico.
- Facoltativamente, un **profilo concrete** `{technology}-releases` (kind concrete,
  repository-kind hosted, native-path, inherits: `{technology}-hosted`) = istanza reale.

**Nota sulla creazione immediata:** tutti i 25 sono **già creabili** come profili hosted con
il modello attuale (repository-kind: hosted + protocollo generico). Non serve modificare il
codice. Il protocollo generico (checksum sidecar + metadata) è sufficiente per tutti.

## 5. Prossimo passo (creazione profili)

Creare i profili hosted **abstract** per ogni tecnologia (25), e i profili **concrete**
per le istanze, salvandoli in `bootstrap-application/src/main/resources/profiles/`.
Verificare che il registry li compili (abstract → VALIDATED_ABSTRACT, concrete →
INSTANTIATED_REPOSITORY) e li monti (hosted).

**Fatto** (commit `02b586b`): 50 profili creati (25 abstract + 25 concrete), tutti
compilano via `ProfileCompilationMain` (exit 0) e il runtime monta 25 repository
concreti. **Ma la compilazione prova solo la sintassi, non il protocollo reale** —
vedere sezione 6.

## 6. Risultati test con client reali e artefatti reali (aggiornato incrementalmente)

> Sezione aggiornata **caso per caso** come richiesto, non a fine batch. Test eseguiti
> con **client reali** (docker, pip, npm, gem, git-lfs) e **artefatti reali** (immagine
> Docker costruita, package `six`, `lodash`, `rake`, oggetto LFS) contro il registry
> avviato in esecuzione (jar eseguibile, porta 18082, 25 repository montati).

### Risultati reali per tecnologia (verificati)

| Tecnologia | Client reale | Artefatto reale | Esito reale | Livello blob storage generico |
|---|---|---|---|---|
| **Docker** | `docker push` + `docker pull` | immagine `alpine:latest` + layer/config/manifest reali | **PASS** (exit 0) — Registry V2 protocol implemented: `/v2/` version check, POST/PATCH/PUT blob upload, GET/HEAD blob, GET/PUT/HEAD manifest, tags/list | ✅ (blob storage + Registry V2 adapter) |
| **NPM** | `npm install` | `lodash` | **FAIL** — `GET /npm-releases/lodash → 404` (no NPM registry API) | ✅ (blob arbitrario) |
| **PyPI** | `pip install` (venv) | `six` | **FAIL** — `Could not find a version...` (no `/simple/` API) | ✅ (blob arbitrario) |
| **RubyGems** | `gem install --source` | `rake` | **FAIL sul registry** — `specs.4.8.gz → 404`; l'installazione riuscita è **finta**: ricaduta su rubygems.org | ✅ (blob arbitrario) |
| **Git LFS** | `git lfs push` | oggetto LFS `big.bin` | **FAIL** — `fatal: repository not found` (no git smart HTTP) | ✅ (blob arbitrario) |

### Interpretazione corretta

Il registry espone **solo** `/repository/{repo}/{*path}` (PUT/GET blob) e
`/profiles/compile`. **Non espone** il protocollo di nessun package manager reale:
Docker Registry V2 (`/v2/`), PyPI simple API (`/simple/`), NPM registry API
(`/<package>`), RubyGems index (`specs.4.8.gz`), git smart HTTP, Maven layout
(`maven-metadata.xml`, `.pom`, `.jar`), crates.io index, repo db Pacman, ecc.

**Conclusione sulla matrice:** la matrice di compatibilità originaria era **errata**
perchè equiparava "blob storage generico" a "protocollo reale che un client parla".
I due livelli sono distinti:

1. **Livello blob storage generico** — il registry immagazzina blob arbitrari
   indirizzati per digest, con checksum sidecar + metadata. **Funziona per tutti i 25**
   (verificato per Docker: PUT/GET/sidecar/metadata OK).
2. **Livello protocollo reale** — ogni client reale parla il **proprio** protocollo
   (endpoint, layout, headers, media types). **Ora il primo funziona**: il Registry V2
   protocol (spec comune del macro-gruppo A) è implementato (commit `a9354ee`) e un
   **reale `docker push` + `docker pull` di un'immagine reale passano (exit 0)**.
   Gli altri restano non implementati: npm install, pip install, gem install,
   git-lfs push → **FAIL** (protocolli assenti).

### Stato onesto per tecnologia

- **Docker**: `@implemented-and-validated` (commit `a9354ee`) — Registry V2 protocol
  implemented; real `docker push` + `docker pull` di un'immagine reale passano (exit 0).
- **NPM**: `@partial` — blob storage OK, registry API **assente**.
- **PyPI**: `@partial` — blob storage OK, simple API **assente**.
- **RubyGems**: `@partial` — blob storage OK, index **assente**.
- **Git LFS**: `@partial` — blob storage OK, git smart HTTP **assente**.

### Prossimo lavoro per il protocollo reale

Per far funzionare i client reali serve implementare, per tecnologia, il **protocollo**
che il client parla (adapter/route dedicati), non solo il blob store generico. Ogni
protocollo è un caso da scoprire e documentare in questa matrice **incrementalmente**
(un caso alla volta, come richiesto).

## 7. Macro-gruppi di protocollo (spec comune + dettagli diversi)

> **Correzione architetturale (dal feedback utente):** le 25 tecnologie **non sono
> 25 protocolli separati**. I protocolli internamente appartengono a **macro-gruppi**
> con una **spec comune** e **alcuni dettagli diversi** per tecnologia. Il registry
> deve implementare la **spec comune per macro-gruppo** (una volta), e i **dettagli
> per tecnologia** restano nel profilo (paths, media types, formato indice/metadata).
> Non serve un adapter per ciascuna delle 25 tecnologie.

### Macro-gruppo A — Content-Addressed Blob (CAS)

**Tecnologie:** Docker, OCI, Git LFS, Hugging Face.

**Spec comune:** identità = digest del contenuto (sha256); blob immutabile indirizzato
per digest; dedup sul digest; un documento "manifest/config" che **referenzia i blob
per digest**; flusso upload (inizia → carica → commit/verifica digest); HEAD sul digest
per dedup; media types e layout **per tecnologia**.

**Dettagli per tecnologia (diversi):**

| Tecnologia | Endpoint/layout reale | Media type | Indice/ref |
|---|---|---|---|
| Docker/OCI | `/v2/<name>/manifests/<ref>`, `/v2/<name>/blobs/<digest>`, upload `POST/PATCH/PUT` | `application/vnd.docker.*` / `application/vnd.oci.*` | tag come ref |
| Git LFS | `POST /<repo>/info/lfs/objects/batch`, upload/download via `href` | `application/vnd.git-lfs+json` | pointer file LFS |
| Hugging Face | `/<repo>/resolve/<path>`, `POST /api/...` | `X-Linked-Size` / `X-Linked-ETag` | metadata via `?expand=` |

### Macro-gruppo B — Version-Addressed Package

**Tecnologie:** Maven, Gradle, NPM, Cargo, CocoaPods, Composer, Conan, Conda, Helm,
Pub/Flutter, PyPi, RubyGems, R, NuGet, Go Modules.

**Spec comune:** identità = nome package + versione → path artefatto (immutabile per
versione); un **indice di versione** (elenco delle versioni disponibili, per la
risoluzione); download artefatto per nome+versione; il client risolve latest/versione
→ artefatto.

**Dettagli per tecnologia (diversi):**

| Tecnologia | Indice | Layout artefatto | Formato |
|---|---|---|---|
| Maven | `maven-metadata.xml` | `groupId/artifactId/version/artifact-version.jar` (+`.pom`) | XML |
| PyPI | `/simple/<pkg>/` (HTML) | `<pkg>-<ver>.whl` / `.tar.gz` | wheel/sdist |
| NPM | `GET /<pkg>` (JSON) | `/<pkg>/-/<tarball>` | `application/vnd.npm.install-v1+json` |
| RubyGems | `specs.4.8.gz` | `gems/<name>-<ver>.gem` | gem |
| Cargo | sparse index (`index.crates.io/config.json`, `index/<name>/<ver>`) | `GET /api/v1/crates/<name>/<ver>/download` | crate |
| Go Modules | `/<mod>/@v/list`, `@latest`, `@v/<ver>.info/.mod/.zip` | `/<mod>/@v/<ver>.zip` | go.mod |
| NuGet | `v3-flatcontainer/<id>/index.json` | `/<id>/<ver>/<id>.<ver>.nupkg` | nupkg |
| Helm | `index.yaml` | `/<chart>-<ver>.tgz` | chart |
| Conda | `repodata.json` per channel | `/<channel>/linux-64/<pkg>.conda` | conda |
| CocoaPods | `all_pods_versions_*.txt` | `/<name>/<ver>/<name>-<ver>.tar.gz` | pod |
| Composer | `packages.json` | `p2/<vendor>/<name>.json`, `dist/...` | composer |
| Conan | `GET /v2/conans/<pkg>/<ver>/...` | `GET /v1/conans/...` | conan |
| Pub/Flutter | `GET /api/packages/<name>` | `packages/<name>/versions/<ver>/<name>-<ver>.tar.gz` | pub |
| R | `PACKAGES` | `src/contrib/<pkg>_<ver>.tar.gz` | R package |
| Gradle | (layout Maven) | come Maven | come Maven |

### Macro-gruppo C — Distribution / Ecosystem

**Tecnologie:** Apt-Get, Pacman, Yum, Ansible, Terraform, P2.

**Spec comune:** **metadata di repository** (indice che descrive l'intero set di
package + **firma**); package file a path noti (referenziati dal metadata); metadata
**firmato** (per trust).

**Dettagli per tecnologia (diversi):**

| Tecnologia | Metadata | Package layout | Firma |
|---|---|---|---|
| Apt-Get | `Packages.gz` + `Release`/`InRelease` | `pool/.../pkg.deb` | InRelease (signed) |
| Yum | `repodata/repomd.xml` + `primary.xml.gz`/`filelists.xml.gz` | `Packages/.../pkg.rpm` | repomd.xml (signed) |
| Pacman | `{repo}.db.tar.gz` + `{repo}.files.tar.gz` | `os/<arch>/pkg.pkg.tar.zst` | `.db` (signed) |
| Ansible | `collections/index.json` + `collections/ansible_collections/<ns>/<name>/...` | `GET /api/v3/...` | collection |
| Terraform | `/v1/...` registry protocol | provider/version download | `.terraform` metadata |
| P2 | `artifacts.xml` + `content.xml` | `plugins/...jar` | p2 (signed) |

### Implicazione per l'implementazione

- **Non** implementare 25 adapter. Implementare **la spec comune per macro-gruppo**
  (3 macro-gruppi: A, B, C), una volta ciascuna.
- I **dettagli per tecnologia** (paths, media types, formato indice/metadata) sono
  **portati dal profilo YAML** (o da un `protocol` esteso nel profilo), non dal codice.
- Il registry resta **package-manager-agnostic**: il codice espone le **spec di
  macro-gruppo**, mai il nome di una tecnologia.

### Ordine di implementazione consigliato (per macro-gruppo, non per tecnologia)

1. **Macro-gruppo A (CAS)** — pilota: **Docker Registry V2** (la spec `/v2/` comune a
   Docker/OCI), poi Git LFS, poi Hugging Face. Il blob store generico già copre il
   livello blob; serve la **route/spec V2**.
2. **Macro-gruppo B (version-addressed)** — pilota: **Maven layout** (già parzialmente
   mappato), poi PyPI simple API, NPM registry API, RubyGems index.
3. **Macro-gruppo C (distribution)** — pilota: **Apt-Get/Pacman** (metadata firmato).

> Ogni caso reale scoperto va documentato **incrementalmente** in questa matrice
> (un macro-gruppo alla volta), come richiesto.
