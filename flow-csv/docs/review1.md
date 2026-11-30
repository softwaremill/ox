# flow-csv API review #1

Date: 2026-11-24. Branch: `csv-flow-2`, at commit `36cbf60` plus uncommitted work.

Four independent reviewers, each given a disjoint slice of the module and no access to the
others' conclusions: core data types, format configuration layer, codec + error model, and an
outside-in read as a first-time user. Findings below are consolidated and de-duplicated.

Findings in §1 were **verified by compiling and running probes against this tree**; the probe
files were deleted afterwards. Findings in §2 come from reading only — they are specific and
file-anchored, but have not been executed.

---

## 1. Verified by execution

### 1.1 `mapData` lies about its own return type at runtime

`CsvFlow.scala:50-54` (and identically `:83-85`)

```scala
def mapData[U](f: T => U): CsvFlow[U] =
  onData(_.map {
    case cm: Comment => cm
    case t           => f(t.asInstanceOf[T])
  })
```

The `case cm: Comment` arm is a runtime type test that assumes `T` and `Comment` are disjoint.
`T` is unbounded, so `CsvFlow[Comment]` is a legal type.

Probe: `CsvFlow.of(Flow.fromValues(Comment("hi"))).mapData(cm => cm.toString.toUpperCase)`
type-checks as `CsvFlow[String]` and emits

```
out=List(Comment(hi)) classes=List(ox.flow.csv.CsvRecord$Comment)
```

`f` is never invoked. The flow emits `Comment` values under a `CsvFlow[String]` static type —
heap pollution, surfacing as a `ClassCastException` at some unrelated downstream consumer.

Reachable without any user-written cast, via 1.2.

### 1.2 `+T` defeats the comment-exclusion invariant

`CsvFlow.scala:27`, `:30`

`HeadedOptCsvFlow`'s scaladoc says "Comments are not possible". With `+T`, `PlainCsvFlow[Row]`
widens to `PlainCsvFlow[Row | Comment]` by ordinary subsumption, after which `mapDataPlain`
accepts `_ => Comment(...)`.

Probe: both the widening and `widened.mapData(_ => Comment("injected"))` compile, and the
result runs, emitting `List(Comment(injected))` from a `HeadedOptCsvFlow`.

So after one widening the "no comments" claim is false of the value while the type still says
`HeadedOptCsvFlow`. `PrinterFormat[-Repr]` being contravariant stops the polluted value reaching
the Apache printer, so this is a broken invariant rather than a crash on its own — but it is
the door through which 1.1 becomes reachable from safe code.

Making the four types invariant in `T` closes 1.1 and 1.2 together. No site in the module was
found relying on covariance in `T`; the subtyping that `FormatBuilderDslTest.scala:78` depends
on is between the four *types*, not in `T`.

### 1.3 `build[T]` silently produces a wrongly-shaped format

`Format.scala:284-293`

`build[T]` dispatches through three `inline if`s on `macros.isSubtypeOf`. `isSubtypeOfImpl`
(`macros.scala:24-26`) is a plain if/else always yielding a literal `true`/`false`, so the
condition is never "stuck" and the `inline if` never fails to reduce. On an abstract `S` every
test answers `false` and control falls through to the final `else noHeader[T, S]`.

Probe:

```scala
def generic[S](b: Format.Builder[S]) = b.build[Plain]
generic(Format.Builder.MongoDbCsvParse)   // seed carries ForceHeader
// => ox.flow.csv.format.Format$package$Format$NoHeaderFormat
```

Compiles clean, no warning. Any user who factors a builder pipeline behind a helper — a test
fixture, a method returning a configured format — gets a `NoHeaderFormat` where the settings
say otherwise, and the header line is then decoded as a data row.

The guard this needs already exists and is **never called**: `macros.isNothing`
(`macros.scala:18-22`) has zero call sites, referenced only in the comment at `Format.scala:289`
and in its own definition. Cheapest fix in the spirit of the existing code: make the final
`else` an `error`, and give the no-header case its own explicit marker
(`HeaderModeSetting[ForceData]` already exists), so fall-through means "unknown" not "default".

Related, same mechanism: `Builder[Nothing]` takes the *first* branch (`Nothing` is below every
marker, so every test says `true`).

### 1.4 `withHeaderMode` ignores call order

`Format.scala:325-326`, dispatch at `:290-292`

Probe: `.withHeaderMode[ForceData].withHeaderMode[ForceHeader]` and the reverse order both
produce `ForcedHeaderFormat`.

`S` is an intersection and intersection is commutative, so the second call does not override
the first — the dispatch order inside `build` decides and the user's call order is ignored. A
user writing `Builder.MongoDbCsvParse.withHeaderMode[ForceData]`, reasonably expecting to
override a seed that already carries `ForceHeader`, silently gets the forced header. The method
reads like a setter and behaves like an accumulator.

### 1.5 The compiler's own error message gives an import path that does not compile

The objects are `ox.flow.csv.codec.default.missingDataFallback` / `.nullFallback`. The
user-facing text says `codec.defaults.missingData` / `defaults.nullData` — wrong on both
segments. Six occurrences:

| Location | Says |
|---|---|
| `MissingDataFallback.scala:17` (`@implicitNotFound`) | `import ox.flow.csv.codec.defaults.missingData.given` |
| `MissingDataFallback.scala:7` (scaladoc) | same |
| `NullFallback.scala:15` (`@implicitNotFound`) | `import ox.flow.csv.codec.defaults.nullData.given` |
| `NullFallback.scala:6` (scaladoc) | same |
| `default.scala:5-6` (scaladoc) | `defaults.all.given`, `defaults.missingData.given`, `defaults.nullData.given` |
| `decisions.md:98-108` | same family |

This is the module's most common compile error, and the message that fires on it names a
nonexistent import. `NullFallback.scala:13-16` additionally names type `NullData`, which no
longer exists ("No NullData instance for…", "Provide your own: given NullData[${T}]").

Not a docs nit: `@implicitNotFound` text is user-facing API.

### 1.6 Half the type lattice and half the phantom settings serve a feature that is not wired in

Verified by grep over `flow-csv`, `flow-csv-compilation-tests`:

- `extractCommentsAsRecords` (`Format.scala:476-479`) — defined, documented, **zero callers**.
- `isSubtypeOf` is called at nine sites. None query `IgnoreEmptyLines` or `CommentMarker[C]`.
- `OptionalHeaderFormat.parseData`'s own comment concedes it (`Format.scala:535`): "No comment
  marker is wired into parsing yet".

Consequence: `withCommentMarker('#')` sets the Apache marker, Apache strips those lines, and
nothing recovers them — **the setting silently drops data**. Meanwhile `FullCsvFlow$`,
`HeadedFullCsvFlow`, `mapHeaderComments`, `unsafeHeaded`, `unsafeFromBacking` and the three-arg
`CsvFlow.of` are all public surface reachable from no format: every `ParserFormat`/`PrinterFormat`
in the module is over `HeadedOptCsvFlow`, `HeadedCsvFlow`, or bare `Flow[T]`.

`IgnoreEmptyLines` is carried through all ten builder seed types, inflating every signature,
and read by nothing — the runtime `settings.ignoreEmptyLines` is what actually works.

This bears on the header/comment coupling fixed earlier in this session: the `Option`-bundling
that made `(comments, None, rows)` unrepresentable is correct, and currently load-bearing for
a code path that never executes.

Timing note: the `@targetName`s (`mapDataHeaded`, `mapDataPlain`, `mapDataPlainHeaded`, …) are
part of the ABI. Collapsing the lattice is free before release and a binary break after.

---

## 2. Read-only findings

Specific and file-anchored, not executed.

### 2.1 `DataOrElseHeader` reinterprets a corrupt first row as a header

`HeaderMode.scala:49-52` catches **every** `NonFatal` from `decodeRow` and treats it as proof
the row was a header. `decodeRow` throws `FieldDecodeException`, `MissingColumn` and
`UnexpectedNull`. So a headerless file whose first row has one bad cell does not fail: it
becomes the header, every subsequent row shifts up one, and the caller gets `n-1` records with
no signal. This is the default for `Default`, `Rfc4180`, `Excel`, `Tdf` and their `*Strict`
variants.

`CsvTest.scala:14-18` already demonstrates the sibling case: an all-`String` row type parsed
from `"a,b,c\nd,e,f"` yields two data rows and no header.

The catch also swallows a `SurplusDataHandler` or hand-written `CsvDecoder` that throws
deliberately — the rejection pattern `DataTrimTest.scala:52-57` documents as supported is
defeated on the first row.

### 2.2 No record or line number in any exception

`CsvException.scala:17-32` carries a *column* index; no record number, character offset, or
field name. The information exists — `ApacheRecordMetadataTest.scala:21-22` establishes that
every `CSVRecord` exposes `getRecordNumber`, `getCharacterPosition`, `size`, `isConsistent` —
and is discarded at `Format.scala:485`:

```scala
private def cellsOf(record: ApacheCSVRecord): IArray[String | Null] =
  IArray.unsafeFromArray[String | Null](record.values())
```

Field names are likewise available (`fieldNames: Seq[String]` reaches `HeaderMode.decode` but
never `CsvRowDecoder`), so a failure reports `column 1` rather than field `"age"`.

Highest value-per-effort item in the review: nothing else here is diagnosable in a million-row
file without it.

Related: `adaptAndRethrow` (`Format.scala:438-444`) drops the cause —
`MalformedCsvException(detail: String)` has no cause parameter, though its parent accepts one.
`BackendExceptionTest.scala:46-52` requires no Apache *type* be reachable in the chain, which is
correct and well-tested; retaining a captured character position would satisfy both goals.

### 2.3 No per-row error tolerance — and it cannot be added compatibly later

Decode is fused into `parseData` (`Format.scala:545`, `:604`, `:627`: `rows.map(rowDecoder.decodeRow)`)
and the parser lives in an `unsupervised` scope torn down with the element, so catch-and-resume
is impossible. One bad row at 500,000 kills the stream; there is no `Flow` combinator a user can
insert between parse and decode, because there is no seam.

Searching `flow-csv/src/main` for `Either`, `Try[`, `recover`, `attempt` returns two hits, both
in prose comments.

Note the internal inconsistency this exposes: a row that is **too wide** gets a configurable,
recoverable, per-row policy (`SurplusDataHandler` — drop, fold, or reject), while a row that is
**too narrow** or has a bad cell can only kill the stream. The library already decided wide rows
are an expected domain condition; the same reasoning is not applied to the other three cases.

This is in `parseData`'s return type, so it is the one finding here that cannot be fixed
compatibly after release.

### 2.4 `withQuoteMode(AllNonNull)` makes the phantom layer state something false

`decisions.md:281-292` documents that `QuoteMode.ALL_NON_NULL`/`NON_NUMERIC` plus a quote char
make the *parser* infer null from an unquoted empty cell, and closes with: "this needs to be
modeled as a type-level setting that triggers NullFallback requirement." It is not modelled.

So `Builder.Rfc4180.withQuoteMode(Some(QuoteMode.AllNonNull)).build[Plain]` yields a format whose
parser can emit `null` while `S` carries no `NullString` — `hasNullString` is `false`
(`Format.scala:674`), no `NullFallback` is summoned, and the first unquoted empty cell throws
`UnexpectedNull`, whose message reads "the format defines no null string": true, and completely
misleading.

Reachable from the public builder in one call. This is the one place where the type-level layer
makes a false promise rather than an incomplete one.

### 2.5 `-Yexplicit-nulls` is off for the library itself

`build.sbt:119-128` gives `flowCsv` only `-WunstableInlineAccessors`; `-Yexplicit-nulls` appears
solely on `flowCsvCompilationTestsExplicitNulls` (`:147`), which `build.sbt:215-216` states is
deliberately **not aggregated**. So inside the library `String | Null` is `String`, every `.nn`
in `CsvRowDecoder.scala:55,61,63-64` is unverifiable, and the guard rails are enforced only in a
project the build is configured not to run.

The `String | Null` choice is right for the row array — `cellsOf` is a zero-copy
`IArray.unsafeFromArray` rather than an `Option` per cell per row, which matters on a
million-row file. But the ergonomic tax is being paid without collecting the safety: every
consumer converts by hand (`SurplusDataHandler.scala:13`'s own doc example, `DataTrimTest.scala:42,49`
all write `Option(c).getOrElse(...)`).

### 2.6 `mapData[U]` desynchronises the header

`CsvFlow.scala:92` returns `PlainCsvFlow[U]` while carrying the old `HeaderRecord` through
unchanged. `.parse(Format.Rfc4180[Person]).mapData(p => Summary(p.name))` gives a
`PlainCsvFlow[Summary]` whose header still says `name,age`; printing it writes a two-column
header over one-column data. Nothing in the types, the scaladoc, or any test says to call
`.mapHeader(_ => HeaderRecord.derived[Summary])`.

Same class of ill-typing as the header/comment coupling, one level up.

### 2.7 Exception cases the library cannot produce

- `TooManyColumns` (`CsvException.scala:27-28`) is thrown exactly once in the repo — by a *test*
  (`DataTrimTest.scala:54`) demonstrating that a user handler may throw it. The library never
  does, because the default `SurplusDataHandler` drops the surplus. `flowCsvExtensions.scala:47-49`
  lists it under `@throws` anyway.
- `MissingHeader` is thrown only from `CsvFlow.unsafeFromFlow` (`:179`), never from a format,
  despite `CsvException.scala:23`'s doc describing the forced-header case — where
  `ForcedHeaderFormat.parseData` in fact emits an empty stream instead (`Format.scala:620-627`).
- `Builder...build[T]` throws `IllegalArgumentException` from `fromSettingsValidated`
  (`Format.scala:726`) at construction. Asserted by `FormatBuilderDslTest.scala:45-46`,
  documented on no signature.

A sealed ADT advertising cases the implementation retracted gives an exhaustive match branches
that never fire.

### 2.8 `SurplusDataHandler`'s default silently discards data

`SurplusDataHandler.scala:41` installs a universal `given [T]: SurplusDataHandler[T] = (decoded, _) => decoded`
in the companion — applies with no import, for every type and format.

Compare the deliberate asymmetry elsewhere: `MissingDataFallback` primitives require an explicit
import precisely because, per `decisions.md:113`, "they silently substitute values that may mask
data quality issues. Requiring explicit import makes this a conscious choice." Dropping real
cells is strictly larger silent data loss than substituting `0`, and needs no import at all. The
two policies are defended by opposite arguments in the same codebase.

### 2.9 No name-based column binding

Every format is positional. `optionalHeader` passes `macros.fieldLabels[T]` (`Format.scala:682`)
and `ForceHeader.decode` (`HeaderMode.scala:38-39`) pads or truncates the parsed header to the
field count and then never compares it to anything — so a file whose columns are reordered, or
whose names differ, is parsed positionally with the real header discarded. Apache's
`setIgnoreHeaderCase` / `setDuplicateHeaderMode` are pinned off at `Format.scala:756-763` with
"ok - we use our HeaderMode", but `HeaderMode` does not do the matching; the vestigial
`// HeaderMode.matching` TODO at `:771` suggests it was intended.

kantan.csv (`HeaderDecoder`), fs2-data-csv and Python's `DictReader` all support this. For
consuming third-party exports, where column order changes between vendor releases, this is a
functional gap rather than a convenience one.

### 2.10 Documentation points at an API that no longer exists

- `doc/streaming/csv.md` documents `.parseCsv()` / `.renderCsv()` returning flat flows of
  `List[String]`, and promises failures surface as `UncheckedIOException`. The current API is
  `.parse(Format.X[T])` / `.print(fmt)` over case classes; failures are
  `CsvException.MalformedCsvException`. Every line of the page is wrong. Its three
  `mdoc:compile-only` blocks are the only mechanically-verified examples in the module, and
  they are not catching this — so the page is either excluded from mdoc or mdoc is not running.
- `streaming/csv` is **absent** from `doc/index.md:60`'s toctree, while `streaming/json` is
  present — so the page is orphaned from the docs site.
- `README.md` contains zero occurrences of `csv`, and no module list.
- `decisions.md` describes typeclasses that do not exist (`MissingData`/`NullData`,
  `DecoderNull`/`EncoderNull`), an `EmptyRecord` in the flow union that its own later section
  says was dropped (`:190`), and documents `CsvEncoder.encode` as returning `Option[String]`
  (`:81-85`) when it returns `String`. The `:296-333` "Raw notes (historical)" block is
  unedited stream-of-consciousness.
- Public `TODO`s and drafting residue: `CsvRecord.scala:12,21` (`@see todo BuilderDsl.setHeaderMode`,
  naming a type that does not exist), `Format.scala:285-289`, `:768-771`, duplicated scaladoc
  blocks at `Format.scala:481-484` and `:557-575`.

### 2.11 `linesUtf8` silently produces garbage, and no test reads a file

`ChannelReader` (`internal/ChannelReader.scala:12-31`) concatenates incoming strings without
inserting separators, so a line-framed flow parses as one giant record. The `parse` scaladoc
warns (`flowCsvExtensions.scala:38-40`), but `linesUtf8` is the natural choice for a
line-oriented format and nothing guards against it.

Of 38 test files, **none reads or writes an actual file** — the file→parse path has no coverage
at all, which is why this has none.

### 2.12 Derivation gaps

- **Nested products** are neither supported nor rejected: `case class Outer(a: String, inner: Inner)`
  fails at `summonInline[CsvDecoder[Inner]]` with a bare message, rather than flattening (which
  `HeaderRecord.derived` would imply) or erroring clearly.
- **Constructor defaults are bypassed.** `mir.fromProduct(Tuple.fromArray(result))`
  (`CsvRowDecoder.scala:67`) means `case class Row(a: String, b: Int = 42)` gets
  `MissingColumn`/`MissingDataFallback`, not `42`. Defensible — `MissingDataFallback` is the
  library's answer — but undocumented.
- **Decoder-side error messages have no field name.** The encoder side is genuinely good:
  `macros.summonEncoderOrExplain` (`CsvRowEncoder.scala:88-94,111`) keeps the compiler's own
  message and appends a note. The decoder has no equivalent, so a missing `CsvDecoder[MyType]`
  on a 30-column row says neither which field nor what to provide.
- **O(n²) allocation in derivation**, by construction: every recursion step does
  `IArray.concat(IArray(head), <tail>)` (`CsvRowDecoder.scala:107,114,120,127,138,143`). Startup
  cost only, so acceptable — but each step is a separate inline expansion, and the widest type in
  the test suite is five fields (`HeaderRecordDerivedTest.scala:20`) while real CSV runs 50-200
  columns. Worth a compile-time measurement at 100 columns before calling it fine.

### 2.13 Smaller items

- `header` (`CsvFlow.scala:64`, `:79`) discards `rows` without consuming them, so on a parsed
  flow it abandons the rest of the file silently. Arguably correct — lazy, nothing leaks — but no
  test calls `.header` on a *parsed* flow; `UnsafeFromFlowTest.scala:16` and
  `SubtypeProbeTest.scala:25` both use in-memory constructors, where the mechanism differs.
- `ChannelReader.close()` is a no-op (`:33`) with no comment. Release depends entirely on the
  `unsupervised` scope, not the `Reader` contract — correct today, tested by
  `BackendExceptionTest.scala:99-114`, but reads as an oversight and invites a "fix".
  `ChannelReader` also has three `var`s and no synchronisation (correct today: single-threaded
  access from Apache's parser, unstated).
- The scaladoc at `CsvFlow.scala:131` says the encoding uses `Nil.type` for absent comments; the
  code uses `Seq[Nothing]` (`:19`). Not a soundness difference — both are uninhabited by any
  comment, and `Seq`'s covariance is what makes the `PlainCsvFlow <: CsvFlow` bound fall out for
  free — but a mismatch in a deliberately subtle encoding.
- The method matrix is 16 of a possible 24 cells, and the 8 gaps are silent widenings rather than
  errors: `HeadedFullCsvFlow` has no `onData`/`dropHeader`/`toFlow`, so `headed.onData(...)` falls
  through to the `FullCsvFlow$` version and loses `Headed` from the type — exactly the widening the
  design exists to prevent.
- `extension [T](f: T) def print(fmt: PrinterFormat[T])` (`flowCsvExtensions.scala:25`) is an
  extension on **every type**; it pollutes IDE completion across any program doing
  `import ox.flow.csv.*`.
- `withoutNullString` (`Format.scala:316`) clears the runtime setting but leaves `NullString[N]`
  in `S`, so the format still demands a `NullFallback` per field for nulls that can no longer
  occur.
- `withNullString`/`withCommentMarker` track their singleton argument and **nothing reads it
  back** — there is no nullString-vs-commentMarker collision check anywhere, which is evidently
  what the tracking was for. Apache validates delimiter/quote/escape collisions, not this one.
- Predefined dialect settings come from Apache's constants via `Settings.fromApache`
  (`Format.scala:398-413`) and are pinned by no test — `PredefinedFormatWiringTest` asserts which
  typeclasses are required, never that `Format.Excel`'s delimiter is `,`. A behavioural change in
  commons-csv would pass CI.
- Quoted-empty vs unquoted-empty cells are collapsed: `values()` flattens both to `""`. For a
  format with `NullString[""]` this is the NULL-vs-empty-string distinction, which matters for a
  PostgreSQL or MySQL round-trip. Unlike the empty-*line* ambiguity that `decisions.md:55-73`
  correctly calls unresolvable, Apache does carry this one.
- `CsvDecoder[Option[T]]` (`CsvDecoder.scala:19-20`) wraps in `Option(...)`, but `decode` is only
  ever called with a non-null cell (`CsvRowDecoder.scala:62-63` guards it), so the wrapper catches
  only an inner decoder *returning* null — impossible for every stock instance. A reader will
  assume it is the null path. Also: `Option[T]` means "absent or null", never "unparseable",
  which the type looks like it means.
- `CsvDecoder[T | Null]` (`:22-23`) is exactly the `[T]: F[T | Null]` shape that
  `decisions.md:129-145` argues at length must not exist, having caused a real bug. Harmless here
  — it introduces no null — but either the rule is general or the exception needs stating.
- `NullWarningImpl` (`CsvRowEncoder.scala:37-57`) writes to `Console.err` with no switch.
- `MalformedCsvException` is a `case class`, making Apache's message wording (`detail`) a public
  structural field; `BackendExceptionTest.scala:40` already asserts on its text.

---

## 3. Naming

Names a reviewer had to look up or got wrong:

- **`HeadedOptCsvFlow`** — "plain" means *no comments possible*. Guessed as "no header" and as
  "untyped rows", both wrong. Two orthogonal axes (header-certain, comment-free) crossed into
  four names where one word signals either axis.
- **`dropHeader`** — does not return a flow with the header dropped; it leaves the `FullCsvFlow$`
  abstraction entirely, returning `Flow[T | Comment]`. `BackendExceptionTest.scala:27` defines a
  private extension named `rows` that aliases it — the test author reached for the better name
  independently.
- **`unsafeFromFlow` vs `fromFlowFiltered`** — "unsafe" here means "throws `MissingHeader`", a
  total, documented, validating-constructor failure; everywhere else in the same file `unsafe`
  means "casts, trust me" (`unsafeFromBacking`, `unsafeHeaded`, `unsafePlain`,
  `unsafePlainHeaded`, `unsafeFromSettings`). The same prefix carries two incompatible meanings
  in one file. "Filtered" names a mechanism, not a contract, and neither name hints that both
  silently drop a later `HeaderRecord`.
- **`HeaderMode.DataOrElseHeader`** — reads as a declarative preference; the behaviour is "try to
  decode, catch, reinterpret" (see 2.1).
- **`SurplusDataHandler`** — operates on the whole row, unlike its per-field siblings
  `MissingDataFallback`/`NullFallback`. "Handler" vs "Fallback" is the only hint, and its own
  scaladoc has to open by explaining the difference.

Names that read correctly: `onData`/`mapData`, `prependHeader`, `asCsvData`, `parse`/`print`,
`ForceData`/`ForceHeader`.

---

## 4. What the reviewers called good

Independently flagged by more than one:

- **Header presence in the type.** `PlainHeadedCsvFlow[T]` makes "a format that needs a header
  cannot be handed a bare flow of rows" a compile-time fact. kantan.csv, fs2-data-csv and Commons
  CSV all handle this at runtime; one reviewer had not seen it done elsewhere.
- **`HeaderRecord.derived[T]`** (`CsvRecord.scala:18`) — header names from field names, so printed
  header and parsed header agree by construction.
- **Format settings gating typeclass requirements.** `NullString` present ⇒ `NullFallback`
  required; `DisallowRaggedRows` absent ⇒ `MissingDataFallback` required. A strict format imposes
  no typeclass burden at all. Converts a class of silent round-trip bugs into compile errors.
- **`CsvEncoderWithNull` reachable only when the format can represent a null**
  (`CsvRowEncoder.scala:68-73`) — the sharpest type-level guarantee in the module.
- **The missing / null / empty three-state distinction**, and the reasoning for it.
- **`ParserFormat`/`PrinterFormat` variance split** — `+Repr`/`-Repr` with
  `Format[Repr] = ParserFormat[Repr] & PrinterFormat[Repr]`; pays for itself at the printer-only
  `MongoDbCsv`.
- **Apache exception containment.** `adaptAndRethrow` plus `BackendExceptionTest.scala:46-52`,
  which walks the entire cause chain asserting no Apache class name is reachable.
- **Resource handling.** `closeSuppressing` (`Format.scala:499-503`) attaches a close failure as
  suppressed rather than replacing the in-flight one, with the comment explaining why a bare
  `finally` would be wrong. Early termination and downstream-failure unwind are both tested.
- **The widen-to-`[Any]`-while-statically-known derivation trick** (`CsvRowDecoder.scala:101-143`)
  and the `noMissing`/`noNulls` pair documenting the reified-array-component trap at the point of
  pain.
- **The per-dialect research in `decisions.md:32-53`** — per-vendor evidence, with citations, for
  whether each exporter can emit a short row. Better homework than comparable libraries publish.
- **`@publicInBinary` applied consistently** across every inline-reachable member, with
  `-WunstableInlineAccessors` on. Correct and non-obvious.

---

## 5. Suggested order

ABI- and release-sensitive first, since the lattice and the error channel cannot be changed
compatibly later:

1. Make the four `FullCsvFlow$` types invariant in `T`, or bound `T` away from `CsvRecord` — closes
   1.1 and 1.2.
2. Install the `macros.isNothing` guard and make `build`'s fall-through an error — closes 1.3 and
   1.4.
3. Decide the error channel for per-row decode failures (2.3) — it is in `parseData`'s return
   type.
4. Fix the `@implicitNotFound` messages and the three scaladoc import paths (1.5).
5. Thread record number and field name into `FormatViolationException` (2.2) — the data is
   already on the `CSVRecord` and nothing else is diagnosable without it.
6. Wire comments or cut them (1.6). Free before release, a binary break after.
7. Narrow `DataOrElseHeader`'s catch (2.1); model `AllNonNull`'s null inference or reject the
   combination (2.4).
8. Turn on `-Yexplicit-nulls` for `flowCsv`, or drop `String | Null` from public signatures (2.5).
9. One test that reads a real file (2.11); one that calls `.header` on a parsed flow (2.13).
10. Fix `doc/streaming/csv.md`, add it to the toctree, make its examples mdoc-verified; mention
    the module in `README.md` (2.10).
