workspace "Magrathea Registry" "Package-manager-agnostic registry driven by signed YAML profiles, built on Spring Reactive and Java 21 with a database-free MVP." {

  !identifiers hierarchical

  model {
    // ---- C1: Actors ----
    mavenClient = person "Maven Client" "Build tool that reads artifacts and resolves Native Paths to stored content."
    packagePublisher = person "Package Publisher" "Developer or tool that uploads content and publishes References into the Registry."
    registryOperator = person "Registry Operator" "Administrator who registers signed YAML profiles and mounts repositories."

    // ---- C1: External systems ----
    upstreamMaven = softwareSystem "Upstream Maven Repository" "External repository that a proxy repository fetches through; deferred in the MVP." "External"
    clientContent = softwareSystem "Client-Supplied Content" "Content provided by publishers that the Registry ingests as immutable blobs." "External"

    // ---- C1: System ----
    magrathea = softwareSystem "Magrathea Registry" "Package-manager-agnostic registry driven by signed YAML profiles; the code never names a package manager. Spring Reactive and Java 21, database-free MVP." {
      // ---- C2: Containers (separable bounded contexts, co-deployed in one bootstrap artifact) ----
      registryDomain = container "registry-domain" "Pure Java domain: value objects, entities, aggregates, domain services, and invariants. No Spring, Reactor, or infrastructure dependencies." "Java 21; Maven module" "Bounded Context" {
        // ---- C3: Components in registry-domain ----
        snapshotVersion = component "SnapshotVersion" "Record value object with deterministic ordering by buildNumber then deploymentTimestamp and a successor build number." "Java 21 record"
        snapshotState = component "SnapshotState" "Per-GAV state driving SNAPSHOT build numbering and V-level metadata-as-commit." "Java 21" "Component,Planned"
        nativePath = component "NativePath" "Canonical repository path for an artifact." "Java 21" "Component,Planned"
        repositoryRef = component "RepositoryRef" "Reference binding a Native Path to a Blob Digest." "Java 21" "Component,Planned"
        mavenMetadataModel = component "MavenMetadataModel" "Deterministic metadata model for A-level and V-level metadata." "Java 21" "Component,Planned"
        profile = component "Profile" "Abstract behavior bundle or concrete repository instance carried by signed YAML profiles." "Java 21" "Component,Planned"
      }
      registryRepositoryApplication = container "registry-repository-application" "Repository and application ports: the architectural boundaries that the application and infrastructure implement." "Java 21; Maven module" "Bounded Context"
      registryApplication = container "registry-application" "Use-case orchestration that sequences blob publication and reference publication without blocking." "Java 21; Spring WebFlux; Maven module" "Bounded Context"
      registryInfrastructure = container "registry-infrastructure" "Outbound adapters: CAS blob store, durable reference store, transient upload sessions, and external repository I/O, bridging asynchronous I/O without blocking." "Java 21; Spring WebFlux; Maven module" "Bounded Context"
      registryApiAdapter = container "registry-api-adapter" "Inbound adapter: routes, handlers, and controllers following extract -> delegate -> response. Owns no domain rules or orchestration." "Java 21; Spring WebFlux; Maven module" "Bounded Context"
      bootstrapApplication = container "bootstrap-application" "Executable bootstrap that wires the bounded contexts and subscribes at the runtime boundary." "Java 21; Spring Boot; executable JAR" "Bounded Context"

      // ---- C2: Data containers (database-free MVP stores) ----
      casBlobStore = container "CAS Blob Store" "Immutable SHA-256 content-addressed store; identical content stored once and never overwritten. On-disk layout blobs/sha256/<hex-prefix>/<full-hex>." "Filesystem; SHA-256" "Database"
      durableReferenceStore = container "Durable Reference Store" "Small durable current-state store mapping Native Path to Blob Digest; single-writer with conditional updates." "Filesystem" "Database"
      transientUploadSessions = container "Transient Upload Sessions" "In-memory staging for uploads not yet durably committed; not durable across restarts." "In-memory" "Database"
    }

    // ---- C2 relationships (defined at the most specific level; C1 derived) ----
    mavenClient -> magrathea.registryApiAdapter "reads artifacts, resolves Native Paths" "HTTPS"
    packagePublisher -> magrathea.registryApiAdapter "uploads content, publishes References" "HTTPS"
    registryOperator -> magrathea.registryApiAdapter "registers profiles, mounts repositories" "HTTPS"

    magrathea.bootstrapApplication -> magrathea.registryApiAdapter "wires runtime, subscribes at the boundary" "in-process"
    magrathea.registryApiAdapter -> magrathea.registryApplication "delegates use-case calls (extract -> delegate -> response)" "in-process"
    magrathea.registryApplication -> magrathea.registryRepositoryApplication "orchestrates use cases via repository/application ports" "in-process"
    magrathea.registryRepositoryApplication -> magrathea.registryDomain "pure domain model, value objects, invariants" "in-process"
    magrathea.registryApplication -> magrathea.registryDomain "orchestrates use cases over the pure domain model" "in-process"
    magrathea.registryApplication -> magrathea.registryInfrastructure "drives outbound I/O through application ports" "in-process"
    magrathea.registryInfrastructure -> magrathea.registryRepositoryApplication "implements repository/application ports" "in-process"

    magrathea.registryInfrastructure -> magrathea.casBlobStore "writes immutable blobs, deduplicates identical content" "filesystem"
    magrathea.registryInfrastructure -> magrathea.durableReferenceStore "atomic conditional publication (409 stale, idempotent identical)" "filesystem"
    magrathea.registryInfrastructure -> magrathea.transientUploadSessions "stages uploads before durable commit" "in-memory"

    magrathea.registryInfrastructure -> upstreamMaven "proxy fetch (deferred in MVP)" "HTTPS"
    magrathea.registryInfrastructure -> clientContent "ingests client-supplied content into immutable blobs" "HTTPS"

    // ---- C3: domain-internal relationships (planned) ----
    magrathea.registryDomain.snapshotState -> magrathea.registryDomain.snapshotVersion "drives deterministic ordering and successor build number" "in-process"
    magrathea.registryDomain.repositoryRef -> magrathea.registryDomain.nativePath "binds a Native Path to a Blob Digest" "in-process"
    magrathea.registryDomain.profile -> magrathea.registryDomain.repositoryRef "instantiates a repository instance" "in-process"

    // ---- Deployment Environment (minimal, planned) ----
    singleNode = deploymentEnvironment "Magrathea Registry - Single Node Deployment" {
      dockerJvmHost = deploymentNode "Docker/JVM host" "Single-node host running the bootstrap executable JAR that co-deploys all bounded contexts." "Docker / JVM" {
        bootstrapProcess = deploymentNode "Bootstrap Application Process" "Runs the bootstrap executable JAR that co-deploys all bounded contexts." "Java 21 JVM; Spring Boot" {
          containerInstance magrathea.bootstrapApplication
          containerInstance magrathea.registryDomain
          containerInstance magrathea.registryRepositoryApplication
          containerInstance magrathea.registryApplication
          containerInstance magrathea.registryInfrastructure
          containerInstance magrathea.registryApiAdapter
        }

        blobVolume = deploymentNode "CAS Blob Volume" "Immutable SHA-256 content store on a filesystem volume." "Local durable filesystem; blobs/sha256/..." {
          containerInstance magrathea.casBlobStore
        }

        referenceVolume = deploymentNode "Reference Store Volume" "Small durable current-state store on a filesystem volume." "Local durable filesystem" {
          containerInstance magrathea.durableReferenceStore
        }

        uploadSessionsNode = deploymentNode "Transient Upload Sessions" "In-memory staging for uploads not yet durably committed." "In-memory" {
          containerInstance magrathea.transientUploadSessions
        }
      }
    }
  }

  views {
    systemContext magrathea "SystemContext" {
      title "C1 System Context: Magrathea Registry"
      description "Shows the Magrathea Registry as a black box in its environment: actors and external systems. No internal containers are shown."
      include mavenClient
      include packagePublisher
      include registryOperator
      include upstreamMaven
      include clientContent
      include magrathea
      autoLayout lr
    }

    container magrathea "Containers" {
      title "C2 Containers: Magrathea Registry"
      description "Shows the six separable bounded contexts co-deployed in one bootstrap artifact, plus the database-free MVP data stores."
      include mavenClient
      include packagePublisher
      include registryOperator
      include upstreamMaven
      include clientContent
      include magrathea.registryDomain
      include magrathea.registryRepositoryApplication
      include magrathea.registryApplication
      include magrathea.registryInfrastructure
      include magrathea.registryApiAdapter
      include magrathea.bootstrapApplication
      include magrathea.casBlobStore
      include magrathea.durableReferenceStore
      include magrathea.transientUploadSessions
      autoLayout lr
    }

    component magrathea.registryDomain "RegistryDomainComponents" {
      title "C3 Components: registry-domain"
      description "Shows the registry-domain components. SnapshotVersion exists; the remaining domain types are planned and are not code yet."
      include magrathea.registryDomain.snapshotVersion
      include magrathea.registryDomain.snapshotState
      include magrathea.registryDomain.nativePath
      include magrathea.registryDomain.repositoryRef
      include magrathea.registryDomain.mavenMetadataModel
      include magrathea.registryDomain.profile
      autoLayout lr
    }

    dynamic magrathea "AtomicReferencePublication" {
      title "Runtime: Atomic Reference Publication"
      description "A publisher uploads content and atomically publishes a Reference, with conditional revision updates."
      packagePublisher -> magrathea.registryApiAdapter "1. Uploads content, opens a session"
      magrathea.registryApiAdapter -> magrathea.registryApplication "2. Delegates publication"
      magrathea.registryApplication -> magrathea.registryInfrastructure "3. Drives CAS write and reference update"
      magrathea.registryInfrastructure -> magrathea.casBlobStore "4. Writes the immutable blob"
      magrathea.registryInfrastructure -> magrathea.durableReferenceStore "5. Atomically publishes the Reference (409 stale, idempotent identical)"
      mavenClient -> magrathea.registryApiAdapter "6. Reads the published Reference at the Native Path"
      autoLayout lr
    }

    dynamic magrathea "CasBlobUploadDedup" {
      title "Runtime: CAS Blob Upload and Dedup"
      description "Content is uploaded, digest-computed, and deduplicated into the immutable blob store."
      packagePublisher -> magrathea.registryApiAdapter "1. Uploads content"
      magrathea.registryApiAdapter -> magrathea.registryApplication "2. Delegates upload"
      magrathea.registryApplication -> magrathea.registryInfrastructure "3. Drives digest computation"
      magrathea.registryInfrastructure -> magrathea.casBlobStore "4. Computes digest, deduplicates identical content"
      autoLayout lr
    }

    dynamic magrathea "SnapshotStagingMetadataAsCommit" {
      title "Runtime: SNAPSHOT Staging and V-level Metadata-as-commit"
      description "A Timestamped Deployment is staged and committed only after V-level metadata validation against per-GAV SnapshotState."
      packagePublisher -> magrathea.registryApiAdapter "1. Stages a Timestamped Deployment"
      magrathea.registryApiAdapter -> magrathea.registryApplication "2. Delegates staging"
      magrathea.registryApplication -> magrathea.registryInfrastructure "3. Stages the upload"
      magrathea.registryInfrastructure -> magrathea.transientUploadSessions "4. Stages the deployment"
      magrathea.registryApplication -> magrathea.registryDomain "5. Validates V-level metadata against SnapshotState"
      magrathea.registryInfrastructure -> magrathea.durableReferenceStore "6. Commits the deployment (409 stale, idempotent identical)"
      mavenClient -> magrathea.registryApiAdapter "7. Reads V-level metadata served from SnapshotState"
      autoLayout lr
    }

    deployment magrathea "Magrathea Registry - Single Node Deployment" "SingleNodeDeployment" {
      title "Deployment: Single-Node MVP"
      description "Shows the planned single-node deployment: the bootstrap executable JAR co-deploys all bounded contexts, with the database-free MVP stores on a filesystem volume."
      include *
      autoLayout lr
    }

    styles {
      element "Person" {
        shape person
        background #08427b
        color #ffffff
      }
      element "Software System" {
        background #1168bd
        color #ffffff
      }
      element "Container" {
        background #438dd5
        color #ffffff
      }
      element "Database" {
        shape cylinder
        background #2f6f9f
        color #ffffff
      }
      element "External" {
        background #999999
        color #ffffff
      }
      element "Deployment Node" {
        background #e6eef5
        color #1f2933
      }
      element "Planned" {
        background #fff2cc
        color #5f4b00
        stroke #b38f00
      }
    }
  }
}
