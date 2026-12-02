package ox.flow.csv

sealed abstract class CsvException(message: String, cause: Throwable | Null = null) extends Exception(message, cause)
/** Marker trait for errors that should be fixed by format settings alignment */
sealed trait FormatViolationException

object CsvException:

  sealed abstract class ParserException(message: String, cause: Throwable | Null = null) extends CsvException(message, cause)

  object ParserException:

    /** The parsing backend could not read the text as CSV at all.
      *
      * Unrelated to the typed representation: no format would read this. The action is to fix the CSV. parser is at corrupted state.
      */
    final case class MalformedCsvException(detail: String) extends ParserException(s"Malformed CSV: $detail")

    sealed abstract class DecodingException(message: String, cause: Throwable | Null) extends ParserException(message, cause)

    object DecodingException:

      /** @param lineNumber
        *   the record's position in the source, counting from 1, or -1 where it is not known - the decoder is handed cells rather
        *   than records, so a row decoded on its own has no position to report
        * @param rawCells
        *   the record as it arrived from parsing backend before typed representation attempt
       *   @param cause
       *   exception that was origin of failure, can be one of fieldFailures or other
        */
      final class RowDecodeException(
          val fieldFailures: Seq[RowDecodeException.FieldFailure],
          val lineNumber: Long,
          val rawCells: IArray[String | Null],
          cause: Throwable
      ) extends DecodingException(RowDecodeException.messageFor(fieldFailures, lineNumber, cause), cause):

        /** The same failure, with where it happened filled in. The decoder reads cells and knows neither. */
        def at(lineNumber: Long, rawCells: IArray[String | Null]): RowDecodeException =
          RowDecodeException(fieldFailures, lineNumber, rawCells, getCause)
      end RowDecodeException

      object RowDecodeException:

        private def messageFor(fieldFailures: Seq[FieldFailure], lineNumber: Long, cause: Throwable): String =
          val where = if lineNumber < 0 then "" else s" at line $lineNumber"
          fieldFailures match
            case many if many.sizeIs > 1 =>
              s"Cannot decode row$where, ${many.size} fields failed: ${many.map(_.getMessage).mkString("; ")}"
            case _ => s"Cannot decode row$where: ${cause.getMessage}"

        sealed abstract class FieldFailure(message: String, cause: Throwable | Null) extends DecodingException(message, cause):
          def index: Int

        object FieldFailure:

          final class FieldDecodeException(val index: Int, val value: String, cause: Throwable)
              extends FieldFailure(s"Cannot decode column $index from '$value': ${cause.getMessage}", cause)

          final class NullDecodeException(val index: Int, cause: Throwable)
              extends FieldFailure(s"Cannot supply a value for the null at column $index: ${cause.getMessage}", cause)

          final class MissingDecodeException(val index: Int, cause: Throwable)
              extends FieldFailure(s"Cannot supply a value for the missing column $index: ${cause.getMessage}", cause)

          final class UnexpectedMissingColumn(val index: Int)
              extends FieldFailure(s"Missing column at index $index: the format does not allow ragged rows", null)
              with FormatViolationException

        end FieldFailure

        final class SurplusDecodeException(cause: Throwable)
            extends DecodingException(s"Surplus data handler failed: ${cause.getMessage}", cause)

        object SurplusDecodeException:

          final case class TooManyColumns(expected: Int, actual: Int)
              extends RuntimeException(
                s"Too many columns: expected $expected, got $actual, format didnt define handling for surplus data"
              )
              with FormatViolationException

      end RowDecodeException

      /**Failed to decode a header, it will fail whole stream*/
      final class HeaderDecodeException(cause: Throwable)
          extends DecodingException(s"Header mode failed: ${cause.getMessage}", cause)

    end DecodingException

  end ParserException

  /**Raised when user does some programming mistake like passing null for non-null format, signals programming mistake, since printing csv is by design typesafe*/
  sealed abstract class PrinterException(message: String, cause: Throwable | Null = null) extends CsvException(message, cause)

  object PrinterException:

    final case class UnexpectedNull(index: Int)
        extends PrinterException(s"Unexpected null at column index $index: the format defines no null string")

    final class FieldEncodeException(val index: Int, cause: Throwable)
        extends PrinterException(s"Cannot encode column $index: ${cause.getMessage}", cause)

  end PrinterException

end CsvException
