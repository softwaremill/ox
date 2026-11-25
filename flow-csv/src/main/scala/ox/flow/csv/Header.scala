package ox.flow.csv

import ox.flow.csv.format.internal.macros.fieldLabels

import scala.deriving.Mirror.ProductOf
import ox.flow.csv.format.PrinterFormat
/** Represents header record of CSV file
  *
  * @see
  *   [[CommentedHeader]] for a header that can carry a comments
  */
final case class Header(names: String*)

object Header:
  /** Creates header with names same as [[T]] field names
    * @see
    *   [[ProductOf.MirroredElemLabels]]
    */
  inline def derived[T: ProductOf]: Header = Header(fieldLabels[T]*)

final case class CommentedHeader(comments: Seq[Comment], header: Header)

/**Object representing absence of header, similar to None, but specialized for header, useful for formats variance compatibility
 * @note ignored by [[printCsv]] and [[PrinterFormat.writeData]]*/
case object NoHeader
type NoHeader = NoHeader.type
