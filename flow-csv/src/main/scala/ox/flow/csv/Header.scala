package ox.flow.csv

import ox.flow.csv.format.internal.macros.fieldLabels

import scala.deriving.Mirror.ProductOf

trait HeaderLike:
  def names:Seq[String]
  def comments:Seq[Comment]
/** Represents header record of CSV file
  *
  * @see
  *   [[CommentedHeader]] for a header that can carry a comments
  */
final case class Header(override val names: Seq[String]) extends HeaderLike:
  override def comments: Seq[Nothing] = Seq.empty


object Header:
  /** Creates header with names same as [[T]] field names
    * @see
    *   [[ProductOf.MirroredElemLabels]]
    */
  inline def derived[T: ProductOf]: Header = Header(fieldLabels[T].toIndexedSeq)

final case class CommentedHeader(override val comments: Seq[Comment], names: Seq[String]) extends HeaderLike