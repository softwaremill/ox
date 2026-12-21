package ox.flow.csv

import ox.flow.csv.codec.NullT

sealed abstract class CsvException(message: String, cause: Throwable) extends Exception(message, cause)

/** The text isn't valid CSV in the given format, e.g. a quoted cell is never closed. Parsing can't continue past such an error. */
final class MalformedCsvException(message: String, cause: Throwable) extends CsvException(s"Malformed CSV: $message", cause)

/** A record couldn't be decoded into a typed value.
  *
  * @param recordNumber
  *   The 1-based number of the record in the parsed text (a quoted cell might span multiple lines, so this isn't necessarily a line
  *   number), or -1 if the record was decoded outside of parsing.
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

/** Why a single field of a record failed to decode. */
sealed trait FieldFailure:
  def index: Int
  def field: String
  def message: String

object FieldFailure:
  /** The [[ox.flow.csv.codec.Decoder]] threw an exception. */
  final case class InvalidValue(index: Int, field: String, value: String, cause: Throwable) extends FieldFailure:
    def message: String = s"invalid value '$value' of field $field (column $index): ${cause.getMessage}"

  /** There's no cell for the field, and no default value or [[ox.flow.csv.codec.MissingDataFallback]] for its type. */
  final case class MissingValue(index: Int, field: String) extends FieldFailure:
    def message: String = s"missing value of field $field (column $index)"

  /** A [[ox.flow.csv.codec.NullFallback]] or a [[ox.flow.csv.codec.MissingDataFallback]] threw an exception. */
  final case class FallbackFailed(index: Int, field: String, cause: Throwable) extends FieldFailure:
    def message: String = s"fallback of field $field (column $index) failed: ${cause.getMessage}"
end FieldFailure

/** An [[ox.flow.csv.codec.Encoder]] threw an exception, when encoding the given field. */
final class CsvEncodeException(val index: Int, val field: String, cause: Throwable)
    extends CsvException(s"Cannot encode field $field (column $index): ${cause.getMessage}", cause)
