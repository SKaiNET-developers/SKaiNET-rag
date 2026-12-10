# SKaiNET-rag

The RAG layer of the SKaiNET ecosystem: a general skeleton for **local RAG apps in pure Kotlin
Multiplatform**, built on [SKaiNET](https://github.com/SKaiNET-developers/SKaiNET). No Python,
no vendor inference SDK: the same compiled Kotlin indexes the corpus at build time and answers
queries on the device, so build/runtime embedding parity holds by construction. Models and
embedders arrive as [SKaiNET cartridges](https://github.com/SKaiNET-developers/SKaiNET-cartridge)
built from open blueprints.

The repository keeps one structural rule: **`rag-core` never gains a model dependency** — it is
pure retrieval behind the `Embedder`/`Generator` seams, and anything needing weights or an
inference runtime enters as a `rag-embedder-*`/`rag-generator-*` edge module consuming a
cartridge from Maven.

Targets: **jvm · iosArm64 · iosSimulatorArm64 · macosArm64 · wasmJs** (Android consumes the
jvm artifacts; D8 dexes Java 21 bytecode; the browser runs the retrieval stack as Wasm).

## Modules

| Module | What it is |
|---|---|
| `rag-core` | commonMain retrieval stack: tokenizer, Markdown chunker, BM25 inverted index with a **binary sparse (CSR-style) on-disk codec**, brute-force vector index, reciprocal-rank fusion, the **LRB2 bundle container**, embedding-parity contract, output gate, and the `TOOL:`/`ANSWER:` agent loop behind `Embedder`/`Generator` seams. |
| `rag-embedder-skainet` | The deterministic hashed-random-projection embedder on SKaiNET tensors (`skainet-hrp-v1`, 256-d). The floor that makes hybrid retrieval testable, and the weight-free default every target has. |
| `rag-embedder-leaf` | The first **neural** embedder: MongoDB's `mdbr-leaf-ir` (768-d) arriving as the `embedding-leaf-skainet` **cartridge from `~/.m2`** — the first model this skeleton consumes exactly the way the cartridge story says models are distributed. jvm + macosArm64 (tracking the cartridge's targets; iOS waits on upstream klibs). Needs the pinned model snapshot on disk; without it the bundle degrades to BM25 with a logged reason. |
| `rag-index-turbovec` | A quantized `VectorIndex`, SKaiNET's `TurboQuantIndex` (a port of the Rust library turbovec), 2 to 4 bits per dimension instead of 32. Built at bundle time, carried in the bundle's `vectors.index` section, opened at run time through a `VectorIndexProvider`. Uses `skainet-index-turbovec` from the SKaiNET BOM. |
| `rag-index-cartridge` | A `VectorIndex` served by a **retrieval cartridge pack**: the pack is verified against the host's trusted keys, its native runtime is loaded, and every search is one call through the Cartridge Runtime ABI. The first module here that uses a cartridge as a pack and not as a Kotlin library. JVM only, Java 22 or newer; needs `cartridge-host-jvm` in `~/.m2`. |
| `rag-runtime` | The `LocalRag` facade: bundle bytes in, passages out. The bundle manifest's model id selects one of the configured `EmbedderProvider`s (HRP by default; hosts list the cartridge providers they compiled in), then the parity check guards the space; any mismatch degrades loudly to BM25-only, which is a supported state. The `Generator` seam is where a generator cartridge (llm/v1) plugs in. |
| `rag-bundler` | JVM CLI: Markdown docs in, one `.lrb` bundle out, embeddings computed **in-process** through the same embedder the runtime uses (`--embedder hrp\|leaf`). |
| `samples/corpus-java` | The demo-corpus generator: vendored [Java Version Almanac](https://javaalmanac.io) JSON (LTS releases 8–25, CC BY-SA 4.0) in, Markdown documents out — facts from the data, prose from templates in this repo, deterministic for a given snapshot. Output is checked in under `samples/docs-java`. |
| `samples/cli` | One common-source CLI compiled both as a JVM app and a **native macosArm64 executable**, answering from the same bundle. |
| `samples/app` | The **Compose Multiplatform** sample: the entire UI (search screen, status, passage cards) is one `commonMain` `App()` composable shared by Android, desktop and iOS; the bundle ships as a compose resource so every target loads identical bytes. `samples/app-android` is the thin `com.android.application` shell AGP 9 requires (KMP module + application plugin cannot share a module). |
| `samples/web` | The **browser demo**: the same `LocalRag` runtime compiled to Kotlin/Wasm behind a static HTML page — hybrid retrieval (BM25 + SKaiNET HRP vectors, ~700 KB of script + wasm) entirely in the tab, serving the same checked-in bundle the apps ship. `?q=…` deep-links a query. `wasmJsBrowserDistribution` emits a folder any static host (GitHub Pages included — see `.github/workflows/pages.yml`) serves as-is. |
| `samples/site-search` | The **static-site search widget**: the engine as a documentation site would embed it — one `<div>` + one `<script data-bundle=…>` tag, and every result links to the page and `#heading` anchor its chunk came from (`Passage.href`, carried in the bundle via the bundler's `--url-base`/front-matter `url:`). The sibling `generator` module renders the demo corpus into those pages with anchors from the same `Slugs` rule the chunker used, so links are correct by construction. |
| `site-search/search-core` | **L1 of the site-search engine**: the retrieval stack compiled to Kotlin/Wasm behind a three-call `@JsExport` boundary; `packDist` emits the deployable engine folder — the compiler's own ES modules (415 KB wasm (~155 KB compressed), no bundler pass) plus `glue/skainet-search.js`, the handwritten public JS API (`skainetSearch.init({bundleUrl})` → flat hits `{url, anchor, title, heading, text, score, source, component, headingPath}`). |
| `site-search/indexer` | The **build-time half**: neutral page/section records (JSON) in, one deterministic `.lrb` out, embeddings computed through the same compiled HRP the browser queries with. Targets jvm + `wasmJs(nodejs)` — the test suite pins one FNV digest of the fixture bundle on **both** targets. |
| `site-search/antora-extension` | **`@skainet/antora-site-search`** (npm, Node ≥ 22): hybrid search for [Antora](https://antora.org) sites in one playbook line — parse5 extraction of the rendered pages, the wasm indexer in-process, `_search/search.lrb` + engine published with the site, and the same `SITE_SEARCH_PROVIDER` UI contract as antora-lunr-extension so existing UI hooks light up. |

## Quick start

```bash
./gradlew build                      # compiles + tests every target (incl. iOS sim, macOS)
./gradlew :samples:corpus-java:run --args="--data $PWD/samples/corpus-java/data --out $PWD/samples/docs-java"
./gradlew :rag-bundler:run --args="--docs $PWD/samples/docs-java --out $PWD/build/demo/docs.lrb --content-version 1 --categories release,jvm,language,api,tools,internal"
./gradlew :samples:cli:jvmRun --args="$PWD/build/demo/docs.lrb 'which JEP introduced virtual threads'"
./samples/cli/build/bin/macosArm64/releaseExecutable/cli.kexe build/demo/docs.lrb "class file version of Java 17"
```

The same retrieval in the browser — build the Wasm demo and serve it from any static file
server (everything after the one corpus fetch stays in the tab):

```bash
./gradlew :samples:web:wasmJsBrowserDistribution
python3 -m http.server -d samples/web/build/dist/wasmJs/productionExecutable 8080
open "http://localhost:8080/?q=which+JEP+introduced+virtual+threads"
```

And as a **site search engine** — the widget plus the rendered demo pages it links into:

```bash
./gradlew :samples:site-search:wasmJsBrowserDistribution :samples:site-search:generator:run \
  --args="--docs $PWD/samples/docs-java --out $PWD/samples/site-search/build/dist/wasmJs/productionExecutable/pages"
python3 -m http.server -d samples/site-search/build/dist/wasmJs/productionExecutable 8081
open "http://localhost:8081/?q=which+JEP+introduced+virtual+threads"
```

The **site-search engine** proper — packed dists, the indexer's cross-target tests, and the
Antora extension's suite against the real wasm engine (Node ≥ 22):

```bash
./gradlew :site-search:search-core:packEngineNpm :site-search:indexer:packNpm \
  :site-search:indexer:jvmTest :site-search:indexer:wasmJsTest
cd site-search/antora-extension && npm install && npm test
node ../search-core/smoke/smoke.mjs ../search-core/build/dist/engine \
  ../../samples/app/src/commonMain/composeResources/files/docs.lrb
```

The same corpus with **neural vectors** instead of the hashed projection — publish the
`embedding-leaf-skainet` cartridge to `~/.m2` (in the blueprints repo:
`./gradlew :blueprints:embedding-leaf-skainet:publishToMavenLocal`, plus its fetch step for the
model snapshot), then:

```bash
./gradlew :rag-bundler:run --args="--docs $PWD/samples/docs-java --out $PWD/build/demo/docs-leaf.lrb --content-version 1 --categories release,jvm,language,api,tools,internal --embedder leaf"
./gradlew :samples:cli:jvmRun --args="$PWD/build/demo/docs-leaf.lrb 'which JEP introduced virtual threads'"
```

The CLI has both providers compiled in; the bundle decides which one runs.

## Bundle format (LRB2)

Flat section table: `magic "LRB2"`, section count, then `(name, u32 length, payload)` triples.

- `manifest.json` — versions, counts, BM25 params, and the embedding parity block (omitted
  entirely for a BM25-only bundle; an explicit null would invite a reader to think one was
  intended).
- `chunks.json` — the displayed/stored chunks.
- `bm25.bin` — the inverted index, CSR in spirit: sorted term dictionary, delta+varint chunk
  ids per posting, exact f32 weighted frequencies. No zeros stored, no JSON parse on load,
  ranking bit-identical to the index the build produced.
- `vectors.bin` — row-major little-endian f32, `chunkCount × dims`, pre-normalized.
- `vectors.index` — optional (format version 3): a prebuilt vector index over the same vectors,
  as bytes `rag-core` carries and does not read. The manifest's `vectorIndex.format` names the
  format, and the runtime opens the section with the `VectorIndexProvider` of that format. The
  format `external-v1` holds no index but the digest of the vectors an index kept elsewhere
  must be built from (see "Serving the vectors from a cartridge pack"). A
  bundle may carry `vectors.bin`, `vectors.index`, or both; without a provider for the format
  the runtime uses `vectors.bin` if present, else BM25 only.
- `clusters.json` — precomputed Q&A, matched by BM25 so it works with no model present.

Encoding is deterministic: identical content → identical bytes.

Format versions: a bundle is written as the lowest version that can express it. Without a
`vectors.index` section that is version 2, with the same bytes as before version 3 existed, so
older runtimes keep reading it. With the section it is version 3, which a version-2 runtime
refuses instead of skipping the section silently.

### Quantized vector index

```bash
./gradlew :rag-bundler:run --args="--docs ... --out ... --content-version 1 \
    --vector-index turbovec [--index-bits 2|3|4] [--no-float-vectors]"
```

At run time the host lists the provider: `LocalRag.Config(vectorIndexes = listOf(TurboQuantVectorIndex.Provider))`.

What to expect, measured on the demo corpus (121 chunks, 256 dimensions) and on a synthetic
corpus of 600 clustered unit vectors:

| | float vectors | 4 bits | 2 bits |
|---|---|---|---|
| Bundle size, demo corpus | 188 KB | 376 KB | 235 KB |
| Same, gzip | 78 KB | 26 KB | 19 KB |
| Recall@10 against the exhaustive search, synthetic corpus | 1.00 | 0.91 | 0.73 |

The index has a fixed part, nearly all zeros, whatever the number of chunks: about 300 KB at
256 dimensions and 4 bits, and it grows with `dims × bits`. Per chunk it needs `dims / 2 + 4`
bytes at 3 or 4 bits and `dims / 4 + 4` at 2 bits, instead of `dims × 4`. So the raw bundle
only gets smaller from a few hundred chunks on (about 340 at 256 dimensions and 4 bits);
compressed in transit it is smaller from the start. Scores are approximations of the
cosine, and the ranking can differ from the float search. The number of dimensions must be a
multiple of 8.

### Serving the vectors from a cartridge pack

The index can also live outside the bundle, in a
[cartridge pack](https://github.com/SKaiNET-developers/SKaiNET-cartridge): a signed directory with
a frozen index and the native library that searches it. `rag-index-cartridge` verifies the pack,
loads it and sends each query through the Cartridge Runtime ABI. The runtime in the pack can be
written in any language; the two packs that exist today use the Rust library turbovec and
SKaiNET's Kotlin port of it.

1. Write the bundle with a reference in place of an index, and export the vectors:

   ```bash
   ./gradlew :rag-bundler:run --args="--docs ... --out docs.lrb --content-version 1 \
       --vector-index external --export-vectors vectors.f32"
   ```

   The bundle's `vectors.index` section (format `external-v1`) then holds the SHA-256 of
   `vectors.f32`, nothing else.

2. Build a pack from `vectors.f32`, in a checkout of
   [SKaiNET-cartridge-blueprints](https://github.com/SKaiNET-developers/SKaiNET-cartridge-blueprints):

   ```bash
   python3 blueprints/retrieval-turbovec-rust/tools/end_to_end.py rust \
       --corpus vectors.f32 --corpus-license <SPDX of your documents> --top-k 20
   ./gradlew -p cartridge-host publishToMavenLocal     # once: the host library this module uses
   ```

   `--top-k` is the number of neighbours the pack returns per query, fixed when it is built. The
   retriever asks for five times `LocalRag.Config.topK`, so 20 serves the default `topK` of 4.

3. Give the runtime the pack and the key you trust:

   ```kotlin
   val keys = mapOf("publisher-2026" to PackVerifier.parsePublicKey(File("publisher.pub").readText()))
   val packs = CartridgeVectorIndex.Provider(Path.of("/path/to/pack"), keys, minimumTopK = 20)
   val rag = LocalRag(LocalRag.Config(loadBundle = { bytes }, vectorIndexes = listOf(packs)))
   ```

   Start the JVM with `--enable-native-access=ALL-UNNAMED`. Call `packs.close()` when done.

The provider refuses a pack that does not verify, a pack whose signed manifest does not list an
input with the digest the bundle names (it was built from other vectors), a pack for another
vector size, and one that returns fewer neighbours than `minimumTopK`. Without a provider for
`external-v1` the runtime uses the bundle's float vectors if it has them, else BM25 only.

Measured on the demo corpus (121 chunks, 256 dimensions, 4 bits, x86_64 Linux, both packs):
`LocalRag` returned the same four passages through the pack as with the float vectors for five
test questions; the pack's nearest neighbour was the true one for 50 of 50 queries, recall@10
0.978. Not measured: search time from the JVM. Limits: Linux x86_64 packs only today; the pack
is a directory next to the bundle, not inside it; a pack is tied to one bundle's vectors, so a
new bundle needs a new pack.

To run the test against a real pack:

```bash
./gradlew -Plocalrag.noLeaf=true :rag-index-cartridge:test \
    -Plocalrag.cartridge.bundle=docs.lrb -Plocalrag.cartridge.pack=/path/to/pack \
    -Plocalrag.cartridge.key=<keyid>=/path/to/key.pub
```

Without these properties that test is skipped and says so.

## Cartridge direction

The `Embedder` and `Generator` seams are the app side of the SKaiNET cartridge contract:

- an **embedder cartridge** fills `Embedder` (`task: "embedding"`, `execution_mode: "eager"` on
  the SKaiNET backend — the path that works on iOS, where dlopen runtimes do not). The neural
  candidates come from SKaiNET-transformers, which already verifies real embedding models: the
  **BERT DSL path** (`llm-inference:bert`, commonMain) covers **LEAF (MongoDB/mdbr-leaf-ir/mt),
  BGE and E5-style** encoders with MEAN/CLS pooling, the sentence-transformers `2_Dense`
  projection, L2 normalization and retrieval prefixes — verified against sentence-transformers —
  and **T5/GTR** adds `GtrEmbedder`. Its `llm-api` module already defines a provider-neutral
  `EmbeddingModel` SPI (`embedQuery`/`embedDocument` asymmetry built in) that our `Embedder`
  seam adapts to in a few lines; decoder families (SmolLM2, Gemma, Qwen, BitNet, Apertus) are
  generation candidates, not embedders;
- a **generator cartridge** fills `Generator` (ADR-011 `llm/v1`; the agent loop, grammar, and
  output gate live here, not in the cartridge);
- the tokenizer ships *inside* a model cartridge as an `artifacts/tokenizer` role, per the spec's
  self-containment rule.

Cartridges are consumed as Maven artifacts (today from `~/.m2`), never as nested source clones.

## Status

The **LEAF-on-BERT
embedder cartridge is wired in** (`rag-embedder-leaf`, consumed from `~/.m2`): the first neural
embedding path, end to end — bundler, runtime selection, JVM and native macOS CLI with
bit-identical scores. Planned next: the generator cartridge (ADR-011 `llm/v1`) behind the
`Generator` seam, iOS for the LEAF path once upstream publishes inference-bert klibs, an Xcode
shell project for `samples/app`'s iOS target, and the Gradle plugin wrapping `rag-bundler`.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) — including the layering rule reviews enforce — and the
[Code of Conduct](CODE_OF_CONDUCT.md) shared with the SKaiNET organization. Licensed under
[MIT](LICENSE).

## Acknowledgements

The architecture is inspired by and based on ideas from Ayushi Gupta's
[LocalRAG](https://github.com/droidyayu/LocalRAG) ("Keep It Local", NextAppCon 2026): the
embedding-parity contract, authored chunk boundaries, gated generation, and the two-keyword
agent grammar. The implementation here is original; provenance details in
[NOTICE.md](NOTICE.md). The demo corpus derives from the
[Java Version Almanac](https://javaalmanac.io) (CC BY-SA 4.0).
