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
memory can be processed. The line terminators must be part of the text, so use `decodeStringUtf8` rather than `linesUtf8`,
which removes them.

There are two ways to decode records:

* `format.decodeNoHeader[T]` decodes each record by the position of the cells: the n-th cell becomes the n-th field of
  the case class. Surplus cells are ignored.
* `format.firstLineAsHeader.decodeHeaderAware[T]` reads the first record as the header, and decodes the remaining ones by
  the column names: each field is read from the column with the same name. The order of the columns doesn't matter, and
  columns which don't correspond to any field are ignored. If a name is repeated, the first such column is used.

Both derive the decoder for a case class: `decodeNoHeader` needs a `RowDecoder`, and `decodeHeaderAware` a
`HeaderDecoder`. These in turn need a `Decoder` for the type of each field (see [custom codecs](#custom-codecs)).

To skip a first record which isn't needed (e.g. a header when decoding by position), use `format.dropFirstLine`.

## Formats

A `CsvFormat` describes the CSV dialect: the delimiter, the quote and escape characters, the record separator, the null
string, and so on. There are predefined formats, matching those of Apache Commons CSV: `Default`, `Rfc4180`, `Excel`,
`Tdf` (tab-separated), `InformixUnload`, `InformixUnloadCsv`, `MongoDbCsv`, `MongoDbTsv`, `MySql`, `Oracle`,
`PostgreSqlCsv` and `PostgreSqlText`.

A format can be customised using its builder. Inconsistent settings, such as a delimiter which is the same as the quote
character, throw an `IllegalArgumentException` when the format is built. The record separator is only used when writing,
as `\n`, `\r\n` and `\r` are all recognised when parsing:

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
    .runWithHeader((header, rows) => (header.cells.toList, rows.runFold(0)((count, _) => count + 1)))
```

The records are read from the same parser as the header, so the flow passed to that function can be run only once, and
only within that function. Otherwise, it fails with an `IllegalStateException`. Decoded values can be combined with the
header in the same way, using `decodeHeaderAware[T].keepInputHeader`. That header describes the columns of the input: to
encode the values again, replace it using `.dropHeader.withCsvFieldHeader`, as they are written in the order of the fields.

## Null cells

Some formats, such as `MySql` or `PostgreSqlCsv`, define a null string (`\N` or an empty unquoted cell). A cell which
matches it is parsed as `NullT`, rather than as a `String`. Hence the records of these formats are of type
`RawRow[String | NullT]` (`RawRow.Nullable`), and those of other formats are of type `RawRow[String]` (`RawRow.Plain`).
A null string can be set using `withNullString`, or removed using `withoutNullString`. `NullT` is used instead of `null`,
so that the compiler checks that null cells are handled, also in projects which don't use `-Yexplicit-nulls`.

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

Formats without a null string, such as `Default`, read an empty cell as an empty string. This is a valid `Option[String]`,
but not an `Option[Int]`, so decoding the record fails. To read empty cells as `None`, either treat all of them as nulls
using `withNullString("")`, or provide a decoder for the given type:

```scala mdoc:compile-only
import ox.flow.Flow
import ox.flow.csv.*
import ox.flow.csv.codec.Decoder

case class Measurement(name: String, value: Option[Int])

given Decoder[Option[Int]] = cell => if cell.isEmpty then None else Some(cell.toInt)

val measurements = Flow.fromValues("a,1\nb,\n").decodeCsv(CsvFormat.Default.decodeNoHeader[Measurement]).runToList()
// List(Measurement(a, Some(1)), Measurement(b, None))
```

## Missing cells

A record might have fewer cells than there are fields, or the header might not name a field. The value of such a field
is provided by a `MissingDataFallback` for its type, if one is in scope (for `Option`s, it's `None`). Otherwise,
decoding the record fails. Default values of the case class's fields are not used.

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

A failure of the flow providing the text is propagated unchanged. As the text is read ahead, up to the `BufferCapacity`
in scope, the last records preceding such a failure might not be emitted.

## Encoding

`encodeCsv` writes values as CSV text, one string per record. To write a header first, use `withCsvFieldHeader` (the
names of the fields) or `withCsvHeader(...)`, and a format with `firstLineAsHeader`. The `RowEncoder` which `encodeCsv`
needs is derived for case classes, using an `Encoder` for the type of each field:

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

A string which equals the null string (e.g. `\N` in the `MySql` format) fails the flow with a `CsvEncodeException`, as it
would be read back as a null. So does a record which would be skipped when read back, as an empty line or a comment.
Formats which trim cells, such as `Oracle`, don't preserve leading and trailing whitespace.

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
