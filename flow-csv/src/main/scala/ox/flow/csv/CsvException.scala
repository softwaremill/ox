package ox.flow.csv

import ox.flow.csv.codec.NullT

sealed abstract class CsvException(message: String, cause: Throwable) extends Exception(message, cause)

/** The text isn't valid CSV in the given format, e.g. a quoted cell is never closed. Parsing can't continue past such an error. */
final class MalformedCsvException(message: String, cause: Throwable) extends CsvException(s"Malformed CSV: $message", cause)

/** A record couldn't be decoded into a typed value.
  *
  * @param recordNumber
  *   The 1-based number of the record in the parsed text, counting all records (including the header and records skipped using
  *   [[CsvFormat.dropFirstLine]]). A quoted cell might span multiple lines, so this isn't necessarily a line number. -1 if the record was
  *   decoded outside of parsing.
  * @param cells
  *   The cells of the record.
  * @param fieldFailures
  *   Why individual fields failed to decode, if the decoder was derived. Empty for failures of other decoders, which are reported as the
  *   cause.
  */
final class CsvDecodeException(
    val recordNumber: Long,
    val cells: IArray[String | NullT],
    val fieldFailures: Seq[FieldFailure],
    cause: Throwable
) extends CsvException(CsvDecodeException.message(recordNumber, fieldFailures, cause), cause):
  private[csv] def at(recordNumber: Long): CsvDecodeException =
    if this.recordNumber >= 0 then this else CsvDecodeException(recordNumber, cells, fieldFailures, getCause)
end CsvDecodeException

object CsvDecodeException:
  private def message(recordNumber: Long, fieldFailures: Seq[FieldFailure], cause: Throwable): String =
    val where = if recordNumber < 0 then "" else s" $recordNumber"
    val why = if fieldFailures.nonEmpty then fieldFailures.map(_.message).mkString("; ") else String.valueOf(cause)
    s"Cannot decode CSV record$where: $why"

/** Why a single field of a record failed to decode.
  *
  * `field` is the name of the field, `column` the 0-based index of the cell it's read from: when decoding by position, the index of the
  * field; when decoding by the header, the index of the column with the field's name, or -1 if there's none.
  */
sealed trait FieldFailure:
  def field: String
  def column: Int
  def message: String

  protected def where: String = if column < 0 then s"field $field (no such column)" else s"field $field (column $column)"

object FieldFailure:
  /** The [[ox.flow.csv.codec.Decoder]] threw an exception. */
  final case class InvalidValue(field: String, column: Int, value: String, cause: Throwable) extends FieldFailure:
    def message: String = s"invalid value '$value' of $where: ${cause.getMessage}"

  /** There's no cell for the field, and no default value or [[ox.flow.csv.codec.MissingDataFallback]] for its type. */
  final case class MissingValue(field: String, column: Int) extends FieldFailure:
    def message: String = s"missing value of $where"

  /** A [[ox.flow.csv.codec.NullFallback]] or a [[ox.flow.csv.codec.MissingDataFallback]] threw an exception. */
  final case class FallbackFailed(field: String, column: Int, cause: Throwable) extends FieldFailure:
    def message: String = s"fallback of $where failed: ${cause.getMessage}"
end FieldFailure

/** A value couldn't be written as CSV: either an [[ox.flow.csv.codec.Encoder]] threw an exception, or the record would be read back
  * differently (e.g. a cell equals the null string).
  *
  * @param column
  *   The 0-based index of the cell, or -1 if the whole record is at fault.
  * @param field
  *   The name of the field being encoded, if the failure occurred in a derived [[ox.flow.csv.codec.RowEncoder]].
  */
final class CsvEncodeException(message: String, val column: Int, val field: Option[String], cause: Throwable = null)
    extends CsvException(message, cause)
