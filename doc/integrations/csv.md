# CSV

Dependency:

```scala
"com.softwaremill.ox" %% "otel-tracing" % "@VERSION@" // TODO
```

## Formats

A `Format` defines how a raw CSV string is parsed into its raw representation, `RawRow[Cell]`.

It determines:

- **Parsing semantics:** how special CSV characters are interpreted, including quoting and the null string (`nullString`).
- **Ambiguity handling:** how ambiguous input is handled, for example, whether empty lines are dropped (`dropEmptyLines`).
- **Cell representation:** some format settings affect the resulting cell type. For example, configuring a null string with `setNullString` results in `RawRow[String | NullT]`.

`NullT` is a special sentinel type representing a null value. Unlike Scala's regular `Null` type, it is disjoint from `String`.

### CSV structure

A `Format` also defines how the first row of the CSV input is interpreted. This is reflected in the output type through `Shape`.

There are two possible interpretations:

1. **Headless CSV:** the first row is treated as data. The resulting type is `DataOnlyCsvFlow[T]`, which is simply an alias for `Flow[T]`.
2. **Header-based CSV:** the first row is interpreted as a header and exposed in the output type. The resulting type is `HeadedCsvFlow[T]`, which can be thought of as a `Flow[(Header, Flow[Data])]`.

Depending on the format configuration, parsing can produce, for example:

```scala
Flow[RawRow[String | NullT]]
```

or:

```scala
HeadedCsvFlow[RawRow[String]]
```

The latter is backed by a `Flow[(String, Flow[String])]`.

### Predefined formats

Ox provides predefined formats through the `Format` companion object, including `RFC4180` and `Postgres`.

All parser formats are headless by default. To interpret the first line as a header, call `.firstLineAsHeader`.

To discard the first line instead, use `.dropFirstLine`.

## Decoders and encoders

### RowDecoders
ox defines two types of decoders:
1. RowDecoder - positional decoding
2. StatefulDecoeder - in particular used for header aware decoding

StatefulDecoeder closely relies to BuildStatefulDecoder and  BuildHeaderBoundDecoder in particular.

BuildStatefulDecoder allows to build StatefulDecoeder out of some state S

In particular this state can be a headers which are used to decode fields with name matching (which is default library behaviour for deriveration for case classes)

library provides deriveration for both of them, and default implementation of BuildStatefulDecoder works for case classes based and match names with S by default.

### RowEncoders
CsvRowEncoder is used for encoding typed representation of data.
header is printed directly by PrinterFormat

### Fields

ParserFormats generate representation of data that encodes a requirement for decoders.

eg. parser with nullString and ignoreEmptyLines can produce
NonEmptyRow[String | NullT], this is signal for row decoder that it can be capable of null handling -  RowDecoder[NonEmptyRow[String|NullT],Out]

library provided decoders decompose features needed during deriveration based on case class fields
relevant typeclasses are:

NullFallback - for formats that declare nullstring
MissingDataFallback - required always, what to do if field for particular type is not in csv
Decoder - how to decode a String to typed case class field

given
case class Person(name:String, age:Int)

trying to summon
RowDecoder[NonEmptyRow[String|NullT],Person]

would require NullFallback for each person fields
note: null fallbacks for Options are always avaliable

default deriveration requires that every case class field is capable of handling missingData
thus it requires MissingDataFallback

PrinterFormats on the other hand declare representation of data that can be output to CSV file.

## Printer and parser formats

The library provides two format abstractions:

```scala
PrinterFormat[-Shape[+_], -T]
ParserFormat[+Shape[+_], +D]
```

`ParserFormat` defines how input data is parsed, while `PrinterFormat` defines how data is serialized.

...

## Flow extensions

The `ox.flow.csv` package provides extension methods for decoding CSV text into typed values and encoding typed CSV flows back into CSV text.

### Decoding CSV

The `decodeCsv` extension method is available on `Flow[String]` and accepts a `DecodingFormat[Out]`. 

DecodingFormat is an entity that composes of parser and decoder and behaves like usual function.

Easiest way to define DecodingFormat is to start from format, then use one of 2 methods:
decodeNoHeader - which is only avaliable when format declares no headed shape
decodeHeaderAware - which is only avaliable when format declares headed shape

example usages may look like
```scala
flow.decodeCsv(Format.Rfc4180.decodeNoHeader[Person])
flow.decodeCsv(Format.Rfc4180.dropFirstLine.decodeNoHeader[Person])
flow.decodeCsv(Format.Rfc4180.firstLineAsHeader.decodeHeaderAware[Person])
flow.decodeCsv(Format.Rfc4180.prependHeader(names).decodeHeaderAware[Person])
flow.decodeCsv(Format.Rfc4180.dropFirstLine.prependHeader(names).decodeHeaderAware[Person])
flow.decodeCsv(Format.Rfc4180.firstLineAsHeader.decodeHeaderAware[Person].keepInputHeader)
```

If each element of the input flow represents exactly one CSV line (without new line character), use `decodeCsvLines` instead. Its same as decodeCsv but adds endLine character to every element:

```scala
flow.decodeCsvLines(Format.Rfc4180.decodeNoHeader[Person])
```

### Encoding CSV

The `encodeCsv` extension method converts typed CSV flows into a `Flow[String]`. It supports both headless and header-based flows.
Since input (headed/headless) already define header, this header is automatically printed.

encodeCsv is overloaded to work with both headless and headed flow.

```scala
flow.encodeCsv(Format.Rfc4180)
```

If you would like to add/drop a header you should work directly on input rather that format or encoder.

```scala
headlessFlow.prependHeader(header).encodeCsv(Format.Rfc4180)
headlessFlow.prependHeader(header).encodeCsv(Format.Rfc4180)
headedFlow.dropHeader.encodeCsv(Format.Rfc4180)
```

Encoding uses a `RowEncoder[In, P]` to convert each input value into the cells expected by the printer. For headed flows, the existing header is preserved while the rows are encoded.

### Printing raw CSV rows

If a flow already contains values in the cell representation expected by the printer, use `printCsvRaw` to write the rows directly. Unlike `encodeCsv`, this method does not require a `RowEncoder`:

```scala
cells.printCsvRaw(Format.Rfc4180)
```

### Low level operations
All low level operations can be done by working with Format, its produced datatype and Decoder, all information format declares is stored in its produced data type.