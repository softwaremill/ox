package ox.flow.csv

import ox.flow.Flow
import ox.flow.csv.codec.{RowEncoder}
import ox.flow.csv.format.{DecodingFormat, HeadedPrinter}
import ox.flow.csv.format.PrinterFormat.HeadlessPrinter

/** Reading a flow of CSV text.
  *
  * {{{
  * flow.decodeCsv(Format.Rfc4180.decodeNoHeader[Person])
  * flow.decodeCsv(Format.Rfc4180.dropFirstLine.decodeNoHeader[Person])
  * flow.decodeCsv(Format.Rfc4180.firstLineAsHeader.decodeHeaderAware[Person])
  * flow.decodeCsv(Format.Rfc4180.prependHeader(names).decodeHeaderAware[Person])
  * flow.decodeCsv(Format.Rfc4180.dropFirstLine.prependHeader(names).decodeHeaderAware[Person])
  * flow.decodeCsv(Format.Rfc4180.firstLineAsHeader.decodeHeaderAware[Person].keepInputHeader)
  *
  * flow.decodeCsvLines(Format.Rfc4180.decodeNoHeader[Person])
  * }}}
  */
extension (csv: Flow[String])
  def decodeCsv[Out](decode: DecodingFormat[Out]): Out = decode(csv, perLine = false)

  /** As [[decodeCsv]], assuming each element of this flow to be one line*/
  def decodeCsvLines[Out](decode: DecodingFormat[Out]): Out = decode(csv, perLine = true)

/** Writing a flow as CSV text.
  *
  * {{{
  * flow.encodeCsv(Format.Rfc4180)
  * flow.encodeCsv(Format.Rfc4180.encodeWithHeaderOf)
  * flow.encodeCsv(Format.Rfc4180.encodeWithHeader(names))
  * }}}
  */
extension [In,P](data: DataOnlyCsvFlow[In]) def encodeCsv(format: HeadlessPrinter[P])(using enc: RowEncoder[In,P]): Flow[String] = format.writeCsv(data.map(enc.encodeRow))
extension [In,P](data: HeadedCsvFlow[P,In]) def encodeCsv(format: HeadedPrinter[P])(using enc: RowEncoder[In,P]): Flow[String] = format.writeCsv(data.transform((h,f)=>(h,f.map(enc.encodeRow))))

/** Writing records that are already the cells a printer takes.
  *
  * {{{
  * cells.printCsvRaw(Format.Rfc4180)
  * }}}
  */
extension [D](rows: DataOnlyCsvFlow[D])
  def printCsvRaw(printer: HeadlessPrinter[D]): Flow[String] = printer.writeCsv(rows)

