package ox.flow.csv.codec

import scala.annotation.publicInBinary
import scala.reflect.ClassTag

/** A CSV record, before it is decoded into a typed value, or after a typed value is encoded.
  *
  * `Cell` is `String` ([[RawRow.Plain]]) for formats without a null string, and `String | NullT` ([[RawRow.Nullable]]) for formats which
  * define one.
  */
sealed trait RawRow[+Cell <: String | NullT] extends Equals:
  def cells: IArray[Cell]
  def size: Int = cells.length

  /** The cell at index `i`, if the record has one. Records might be shorter than expected (ragged). */
  def at(i: Int): Option[Cell] = if i >= 0 && i < size then Some(cells(i)) else None

object RawRow:
  type Plain = RawRow[String]
  type Nullable = RawRow[String | NullT]

  /** A record with at least one cell. Every parsed record is non-empty: an empty line is parsed as a single, empty cell. */
  final case class NonEmpty[+Cell <: String | NullT] private (cells: IArray[Cell]) extends RawRow[Cell]:
    def head: Cell = cells(0)

    // IArray is an array, so the generated equality would compare references
    override def equals(other: Any): Boolean = other match
      case that: NonEmpty[?] => java.util.Arrays.equals(cells.asInstanceOf[Array[AnyRef]], that.cells.asInstanceOf[Array[AnyRef]])
      case _                 => false
    override def hashCode: Int = java.util.Arrays.hashCode(cells.asInstanceOf[Array[AnyRef]])
    override def toString: String = cells.mkString("RawRow(", ", ", ")")
  end NonEmpty

  object NonEmpty:
    def of[Cell <: String | NullT: ClassTag](first: Cell, rest: Cell*): NonEmpty[Cell] = new NonEmpty(IArray.from(first +: rest))

    @publicInBinary private[csv] def unsafe[Cell <: String | NullT](cells: IArray[Cell]): NonEmpty[Cell] = new NonEmpty(cells)

  /** A record with no cells. Written as an empty line, which fails in formats which ignore empty lines. */
  // RawRow[String] rather than RawRow[Nothing], as the cells must be a String[] (also a valid array of `String | NullT`, which erases to
  // `Serializable`), while an array of `Nothing` isn't
  case object Empty extends RawRow[String]:
    val cells: IArray[String] = IArray.empty[String]
end RawRow
