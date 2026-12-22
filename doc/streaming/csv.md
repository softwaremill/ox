# Flows: CSV

Dependency:

```scala
"com.softwaremill.ox" %% "flow-csv" % "@VERSION@"
```

Ox can parse CSV text into records, decode records into case classes, and encode values back into CSV text. Parsing and
writing is done by [Apache Commons CSV](https://commons.apache.org/proper/commons-csv/), so the module is available on
the JVM only.

```scala mdoc:silent
case class Person(name: String, age: Int)
```

## Decoding

`decodeCsv` is called on a `Flow[String]` holding CSV text, split into arbitrary chunks. The argument describes the format,
and how the records are decoded:

```scala mdoc:compile-only
import ox.flow.Flow
import ox.flow.csv.*
import java.nio.file.Paths

Flow
  .fromFile(Paths.get("people.csv"))
  .decodeStringUtf8
  .decodeCsv(CsvFormat.Default.firstLineAsHeader.decodeHeaderAware[Person])
  .filter(_.age > 18)
  .runForeach(println)
```

The text is parsed lazily, as the flow is run: a record is decoded as soon as it's complete, so files larger than the
memory can be processed. Use `decodeCsvLines` if the text is already split into lines without the line terminators,
e.g. by `linesUtf8`. A quoted cell might still span multiple lines.

There are two ways to decode records:

* `format.decodeNoHeader[T]` decodes each record by the position of the cells: the n-th cell becomes the n-th field of
  the case class. Surplus cells are ignored.
* `format.firstLineAsHeader.decodeHeaderAware[T]` reads the first record as the header, and decodes the remaining ones by
  the column names: each field is read from the column with the same name. The order of the columns doesn't matter, and
  columns which don't correspond to any field are ignored. If a name is repeated, the first such column is used.

To skip a first record which isn't needed (e.g. a header when decoding by position), use `format.dropFirstLine`.

## Formats

A `CsvFormat` describes the CSV dialect: the delimiter, the quote and escape characters, the record separator, the null
string, and so on. There are predefined formats, matching those of Apache Commons CSV: `Default`, `Rfc4180`, `Excel`,
`Tdf` (tab-separated), `InformixUnload`, `InformixUnloadCsv`, `MongoDbCsv`, `MongoDbTsv`, `MySql`, `Oracle`,
`PostgreSqlCsv` and `PostgreSqlText`.

A format can be customised using its builder. Invalid combinations of settings throw an `IllegalArgumentException` when
the format is built. These include a delimiter which is the same as the quote character, and settings under which some
values would be read back differently than written, such as an escape character together with a special character
which is one of `r`, `n`, `t`, `b` or `f` (escaped, these are read as control characters). The delimiter is a single character;
the record separator is only used when writing, as `\n`, `\r\n` and `\r` are all recognised when parsing:

```scala mdoc:compile-only
import ox.flow.csv.*

val semicolons = CsvFormat.Default.builder
  .withDelimiter(';')
  .withCommentMarker('#') // lines starting with '#' are skipped
  .withTrim(true)
  .build
```

## Raw records

Instead of decoding, records can be parsed into `RawRow`s, which hold the cells as strings:

```scala mdoc:compile-only
import ox.flow.Flow
import ox.flow.csv.*

val rows = CsvFormat.Default.parseCsv(Flow.fromValues("a,b\n1,2\n")).runToList()
// List(RawRow(a, b), RawRow(1, 2))
```

For a format where the first record is the header, `parseCsv` returns a `HeadedCsvFlow`, which provides the header
along with the remaining records. The header is passed to the function given to `runWithHeader`, which returns `None` if
the input is empty:

```scala mdoc:compile-only
import ox.flow.Flow
import ox.flow.csv.*

val columnsAndCount: Option[(List[String], Int)] =
  CsvFormat.Default.firstLineAsHeader
    .parseCsv(Flow.fromValues("name,age\nalice,30\n"))
    .runWithHeader((header, rows) => (header.cells.toList, rows.runToList().size))
```

The records are read from the same parser as the header, so the flow passed to that function can be run only once, and
only until the function returns (also when it's run in another thread). Otherwise, it fails with an
`IllegalStateException`. Decoded values can be combined with the
header in the same way, using `decodeHeaderAware[T].keepInputHeader`.

## Null cells

Some formats, such as `MySql` or `PostgreSqlCsv`, define a null string (`\N` or an empty unquoted cell). A cell which
matches it is parsed as `NullT`, rather than as a `String`. Hence the records of these formats are of type
`RawRow[String | NullT]` (`RawRow.Nullable`), and those of other formats are of type `RawRow[String]` (`RawRow.Plain`).
A null string can be set using `withNullString`, or removed using `withoutNullString`.

When decoding a format with a null string, the value of each field whose cell is null is provided by a `NullFallback`.
For `Option`s, it's `None`. For other types, it must be provided explicitly; otherwise, decoding doesn't compile:

```scala mdoc:compile-only
import ox.flow.Flow
import ox.flow.csv.*
import ox.flow.csv.codec.NullFallback

case class Item(name: String, price: Option[BigDecimal])

given NullFallback[String] = NullFallback("")

val items = Flow.fromValues("pen\t\\N\n").decodeCsv(CsvFormat.MySql.decodeNoHeader[Item]).runToList()
// List(Item(pen, None))
```

Fallbacks for basic types (empty strings, zeros and `false`) can be imported using
`import ox.flow.csv.codec.default.nullFallback.given`.

## Missing cells

A record might have fewer cells than there are fields, or the header might not name a field. The value of such a field
is, in this order:

1. the default value of the field, if it has one (and, for generic case classes, its type conforms to the field's
   type);
2. the value of a `MissingDataFallback` for its type, if one is in scope (for `Option`s, it's `None`);
3. otherwise, decoding the record fails.

Fallbacks for basic types can be imported using `import ox.flow.csv.codec.default.missingDataFallback.given`, or
together with the null fallbacks using `import ox.flow.csv.codec.default.all.given`.

## Decoding failures

By default, a record which can't be decoded fails the flow with a `CsvDecodeException`. It provides the number of the
record (counting all records in the text, including the header), its cells, and for each field which failed to decode,
the reason and the column it was read from. With `attempt`, such failures are emitted as
values instead, so that the remaining records are still decoded:

```scala mdoc:compile-only
import ox.flow.Flow
import ox.flow.csv.*

Flow
  .fromValues("name,age\nalice,30\nbob,unknown\n")
  .decodeCsv(CsvFormat.Default.firstLineAsHeader.decodeHeaderAware[Person].attempt)
  .runForeach:
    case Right(person) => println(person)
    case Left(e)       => println(s"Skipping record ${e.recordNumber}: ${e.fieldFailures.map(_.message).mkString(", ")}")
```

Text which isn't valid CSV in the given format, e.g. a quoted cell which is never closed, always fails the flow with a
`MalformedCsvException`, as parsing can't continue past it.

## Encoding

`encodeCsv` writes values as CSV text, one string per record. To write a header first, use `withCsvFieldHeader` (the
names of the fields) or `withCsvHeader(...)`, and a format with `firstLineAsHeader`:

```scala mdoc:compile-only
import ox.flow.Flow
import ox.flow.csv.*
import java.nio.file.Paths

Flow
  .fromValues(Person("alice", 30), Person("bob", 40))
  .withCsvFieldHeader
  .encodeCsv(CsvFormat.Default.firstLineAsHeader)
  .encodeUtf8
  .runToFile(Paths.get("people.csv"))
```

Cells are quoted when needed, which can be changed using the builder's `withQuoteMode`. `None` is written as the null
string, so values with `Option` fields can only be written in formats which define one. Raw records can be written using
`format.writeCsv`.

A record which would be read back differently fails the flow with a `CsvEncodeException`, rather than being written.
For example, in the `MySql` format a string equal to the null string `\N` can't be told apart from a null, and in a
format with neither a quote nor an escape character, a cell can't contain the delimiter.

## Custom codecs

The conversions are driven by type classes from the `ox.flow.csv.codec` package:

* `Decoder[T]` decodes a single cell from a `String`, and `Encoder[T, String]` encodes it. Instances are provided for
  basic types, and new ones can be created using `map` and `contramap`.
* `RowDecoder[Row, T]` decodes a whole record by position, and `HeaderDecoder[Row, T]` creates a `RowDecoder` once the
  header is known. `RowEncoder[T, Row]` encodes a value into a record. These are derived for case classes with a single
  parameter list, using the cell-level instances for each field, but can also be provided explicitly. `Row` is
  `RawRow.Plain` or `RawRow.Nullable`: in code which is generic in the format's record type, require the instance as a
  parameter.

```scala mdoc:compile-only
import ox.flow.Flow
import ox.flow.csv.*
import ox.flow.csv.codec.*
import java.time.LocalDate

case class Event(name: String, date: LocalDate)

given Decoder[LocalDate] = summon[Decoder[String]].map(LocalDate.parse)
given Encoder[LocalDate, String] = summon[Encoder[String, String]].contramap(_.toString)

val events = Flow.fromValues("release,2026-12-21\n").decodeCsv(CsvFormat.Default.decodeNoHeader[Event])
val text = events.encodeCsv(CsvFormat.Default).runToList().mkString
```
