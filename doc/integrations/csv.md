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

### Row decoders

The library defines two main types of decoders for CSV rows:

- **RowDecoder:** a positional decoder that decodes a row based on the position of cells.
- **StatefulDecoder:** a stateful decoder that can decode rows using additional contextual state, such as CSV headers.

The `BuildStatefulDecoder` type class constructs a `StatefulDecoder` from some state `S`. In practice, this state is often the CSV header row, which allows decoding fields by matching their names to header names. The library provides automatic derivation of both decoder types for case classes, where fields are matched by name to headers by default.

### Row encoders

`CsvRowEncoder` is used to encode typed values into CSV rows represented as sequences of cells. The header row is handled separately by the printer format when serializing the data.

### Field decoding

Parser formats determine the representation of rows and encode decoding requirements in their output types. For example, a parser configured with a null string and ignoring empty lines might produce rows of type `NonEmptyRow[String | NullT]`. This signals to decoders that null values may be present.

When decoding case classes, the following type classes are relevant:

- `NullFallback`: required for fields when the format declares a null string. It defines how to handle null values during decoding.
- `MissingDataFallback`: required for all fields to specify how to handle missing data.
- `Decoder`: defines how to decode a `String` into the target field type.

For example, given:

```scala
case class Person(name: String, age: Int)
```

attempting to summon

```scala
RowDecoder[NonEmptyRow[String | NullT], Person]
```

requires a `NullFallback` for each field if the format supports null strings. Note that `Option` types always have a built-in null fallback. The default derived decoder also requires a `MissingDataFallback` for every field to handle absent data.

## Printer and parser formats

The library provides two core format abstractions:

```scala
PrinterFormat[-Shape[+_], -T]
ParserFormat[+Shape[+_], +D]
```

`ParserFormat` describes how input CSV data is parsed and the shape and type of the resulting data. Conversely, `PrinterFormat` defines how data of a given shape and type is serialized back into CSV.

...

## Flow extensions

The `ox.flow.csv` package provides extension methods for decoding CSV strings into typed values and encoding typed CSV flows back into CSV text.

### Decoding CSV

A `DecodingFormat` is a composable value that combines a parser format and a decoder. It behaves like a function that converts CSV input into typed output.

Starting from a `Format`, you can create a `DecodingFormat` by calling:

- `decodeNoHeader` — available only when the format declares a headless shape.
- `decodeHeaderAware` — available only when the format declares a headed shape.

Example usages:

```scala
flow.decodeCsv(Format.Rfc4180.decodeNoHeader[Person])
flow.decodeCsv(Format.Rfc4180.dropFirstLine.decodeNoHeader[Person])
flow.decodeCsv(Format.Rfc4180.firstLineAsHeader.decodeHeaderAware[Person])
flow.decodeCsv(Format.Rfc4180.prependHeader(names).decodeHeaderAware[Person])
flow.decodeCsv(Format.Rfc4180.dropFirstLine.prependHeader(names).decodeHeaderAware[Person])
flow.decodeCsv(Format.Rfc4180.firstLineAsHeader.decodeHeaderAware[Person].keepInputHeader)
```

If each element of the input flow represents exactly one CSV line (without a trailing newline character), use `decodeCsvLines` instead. This method behaves like `decodeCsv` but parses each element as a complete CSV line.

```scala
flow.decodeCsvLines(Format.Rfc4180.decodeNoHeader[Person])
```

### Encoding CSV

The `encodeCsv` extension method converts typed CSV flows into a `Flow[String]`. It supports both headless and headed CSV flows. For headed flows, the existing header is automatically printed.

Example:

```scala
flow.encodeCsv(Format.Rfc4180)
```

To add or remove a header, modify the input flow directly rather than the format or encoder:

```scala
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

All low-level operations can be performed by working directly with `Format`, its produced data type, and decoders. All information declared by the format is represented in its produced data type.