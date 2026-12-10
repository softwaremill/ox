package ox.flow.csv.format

import ox.flow.Flow
import ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException
import ox.flow.csv.{DataOnlyCsvFlow, HeadedCsvFlow}
import ox.flow.csv.codec.{BuildHeaderBoundDecoder, RowDecoder}

/** A reading of a CSV file: a dialect, and what to do with the records it yields.
  *
  * Built from a [[Format]], by saying what the file's first record is and then how to read the rest:
  *
  * {{{
  * flow.decodeCsv(Format.Rfc4180.decodeNoHeader[Person])                        // Flow[Person]
  * flow.decodeCsv(Format.Rfc4180.dropFirstLine.decodeNoHeader[Person])          // names in the file, not wanted
  * flow.decodeCsv(Format.Rfc4180.firstLineAsHeader.decodeHeaderAware[Person])   // names in the file, matched
  * flow.decodeCsv(Format.Rfc4180.prependHeader(names).decodeHeaderAware[Person])// names supplied, not in the file
  * flow.decodeCsv(Format.Rfc4180.firstLineAsHeader.decodeHeaderAware[Person].keepInputHeader)
  * flow.decodeCsvLines(Format.Rfc4180.decodeNoHeader[Person])                   // each element is one line
  * }}}
  *
  * A dialect is one already: `flow.decodeCsv(Format.Rfc4180)` reads the records as the cells they parsed to, and naming a
  * target type refines that rather than replacing it. Not sealed for that reason - [[ParserFormat]]
  * is one, and so is anything else that can read a flow of text as something.
  *
  * A value rather than a method on the flow, so that the two halves are chosen where each is known - the dialect and its
  * header shape at the format, the target type at the call - and applied together by [[ox.flow.csv.decodeCsv]]. What a caller may ask
  * for follows from the format's own shape: a dialect that was never told its first record is the names has no names to
  * match against, so [[HeadedParserFormat.decodeHeaderAware]] is not a member of it.
  */
trait DecodingFormat[+Out]:
  /** Reads `data` as this dialect.
    *
    * `perLine` is a fact about the flow and not about the reading: whether an element is a line or a chunk of text is
    * what the caller has, so it arrives here rather than being chosen when the reading was.
    */
  def apply(data: Flow[String], perLine: Boolean): Out

object DecodingFormat:



  /** Reads each record on its own, no names reaching the decoder. */
  private[csv] final class NoHeader[D, T](fmt: HeadlessParserFormat[D], decoder: RowDecoder[D, T])
      extends DecodingFormat[Flow[T]]:
    def apply(data: Flow[String], perLine: Boolean): Flow[T] =
      (if perLine then fmt.parseCsvLines(data) else fmt.parseCsv(data)).map(decoder.decodeRow)

  /** Reads each record against the file's column names, answering with the records alone.
    *
    * The header has done its work - matching names to field positions, once - and is not returned: keeping it would leave
    * two things at different levels beside each other, the names as they were read and the records as they decoded. A
    * caller who wants that pair asks for it by name, with [[keepInputHeader]].
    */
  final class HeaderAware[D, T](fmt: HeadedParserFormat[D], build: BuildHeaderBoundDecoder[D, T])
      extends DecodingFormat[Flow[T]]:
    private def parsed(data: Flow[String], perLine: Boolean) =
      if perLine then fmt.parseCsvLines(data) else fmt.parseCsv(data)

    def apply(data: Flow[String], perLine: Boolean): Flow[T] =
      parsed(data, perLine).unsafeValue
        .flatMap: (header, rows) =>
          // once per file: the reader is built from the one header, and every record is read through it
          val reader = build.build(header)
          rows.map(reader.decodeRow)

    /** The same reading, answering with the header that went in beside the decoded records.
      *
      * The input header, which is what makes this unambiguous: the names as the format carried them, not anything the
      * target would call its own fields. For a dialect told to read them off record zero they are that record; for one
      * handed them out of band they are the caller's own value.
      */
    def keepInputHeader: DecodingFormat[HeadedCsvFlow[D, T]] =
      new DecodingFormat[HeadedCsvFlow[D, T]]:
        def apply(data: Flow[String], perLine: Boolean): HeadedCsvFlow[D, T] =
          parsed(data, perLine)
            .transform: (header, rows) =>
              val reader = build.build(header)
              (header, rows.map(reader.decodeRow))
  end HeaderAware

end DecodingFormat
