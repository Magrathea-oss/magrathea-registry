# Compatibilità Matrice — Hosted Repository Profiles (Magrathea Registry)

> Matrice di compatibilità per accomunare i requisiti di ogni repository nella lista e
> verificarli contro le funzionalità già implementate nel registry (package-manager-agnostic).
> Il codice non nomina mai un package manager (Maven, Docker, Git LFS, ...); il tipo di
> repository (tecnologia) è definito **nel profilo YAML**, non nel codice. Il codice espone
> solo `repository-kind` (hosted/proxy/group) + un protocollo generico (checksum sidecar +
> metadata suffix) portato dal profilo.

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

**Nessuna funzionalità di codice manca** per i profili **hosted** di questi 25 repository:
il registry è technology-neutral e il protocollo generico (checksum sidecar + metadata
suffix) copre tutti. Il tipo/tecnologia è nel profilo (id, layout Native Path, protocollo),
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
