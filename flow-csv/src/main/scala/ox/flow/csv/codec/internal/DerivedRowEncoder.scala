package ox.flow.csv.codec.internal

import ox.flow.csv.CsvException.PrinterException
import ox.flow.csv.codec.{Labelled, RawRow, RowEncoder}
import ox.flow.csv.codec.{Encoder, NullT}
import ox.flow.csv.format.internal.macros

import scala.annotation.publicInBinary
import scala.compiletime.*
import scala.deriving.Mirror.ProductOf
import scala.util.control.NonFatal

/** Encodes `T` into one CSV row. `null` cells are written as the format's null string. */
@publicInBinary
private[csv] object DerivedRowEncoder:

  //explicit type to get over operator precedence
  private[csv] type FieldEncoder[Cell] = Function1[Any, Cell]

  /** @param cellAdmitsNull
    *   whether `Cell` is a type a `null` may inhabit. Where it is not, a `null` reaching a cell is refused rather than written:
    *   the field types this encoder was built from said no value would be absent, so one that is did not come from the data but
    *   from an encoder contradicting its own signature, or from a `null` smuggled into a field whose type forbids it. Either is a
    *   programming mistake, and writing the cell would produce a file this format cannot read back.
    */
  private[csv] final class Impl[In, Cell, Out <: RawRow[Cell]](
      encoders: IArray[FieldEncoder[Cell]],
      size: Int,
      cellAdmitsNull: Boolean,
      val fieldNames: IArray[String]
  )(using ct: scala.reflect.ClassTag[Cell])
      extends RowEncoder[In, Out]
      with Labelled[In]:
    def encodeRow(value: In): Out =
      val product = value.asInstanceOf[Product]
      val result = ct.newArray(size)
      var i = 0
      while i < size do
        val cell = encodeField(encoders, i, product)
        if !cellAdmitsNull && cell == null then
          throw IllegalArgumentException(
            s"Unexpected null at column index $i: the format defines no null string. Use Option for a field that may be absent."
          )
        result(i) = cell
        i += 1
      // a product has at least one field, so the record built from it is never empty
      RawRow.NonEmpty.unsafe(IArray.unsafeFromArray(result)).asInstanceOf[Out]
    end encodeRow
  end Impl

  /** Runs one field's encoder, keeping what it throws inside [[ox.flow.csv.CsvException]].
    *
    * The encoder is user-written, so what it throws is not this module's vocabulary - and a printed flow carries no failures as
    * elements, so this ends the flow either way; wrapping only keeps it in the sealed hierarchy.
    */
  private def encodeField[Cell](encoders: IArray[FieldEncoder[Cell]], i: Int, product: Product): Cell =
    try encoders(i)(product.productElement(i))
    catch
      case e: ox.flow.csv.CsvException => throw e
      case NonFatal(e)                 => throw PrinterException.FieldEncodeException(i, e)

  /** Builds a row encoder for `In`, each field's encoder summoned at the cell the dialect writes.
    *
    * `Cell` is the whole of the configuration: a field whose value may be absent has a [[ox.flow.csv.codec.Encoder]] only at
    * `String | NullT`, so a format with no null string refuses one while it is being summoned rather than when a row reaches it.
    * The format's `nullString` setting still says what such a cell is printed as; it no longer also decides what may be summoned.
    */
  inline def apply[In, Cell, Out <: RawRow[Cell]](inline cellAdmitsNull: Boolean)(using
      mir: ProductOf[In],
      ct: scala.reflect.ClassTag[Cell]
  ): RowEncoder[In, Out] & Labelled[In] =
    type Fields = mir.MirroredElemTypes
    val encoders = summonEncoders[Fields, Cell]
    // the field names come from the same mirror the encoders did, so a header written from them and a record written by
    // them are the same fields in the same order - there is nothing to check between the two
    new Impl[In, Cell, Out](encoders, encoders.length, cellAdmitsNull, IArray.from(macros.fieldLabels[In]))
  end apply

  /** Per field the encoder for the cell this dialect writes.
    *
    * Adapted to a function while the field type is still known, so encoding a row needs no runtime type test. An `Option` field
    * resolves only where `Cell` admits an absent value, which is what makes the requirement a property of the dialect.
    */
  private inline def summonEncoders[Fields <: Tuple, Cell]: IArray[FieldEncoder[Cell]] =
    inline erasedValue[Fields] match
      case _: EmptyTuple => IArray.empty[FieldEncoder[Cell]]
      case _: (h *: t)   =>
        val head: FieldEncoder[Cell] =
          val e = encoderFor[h, Cell]
          v => e.encode(v.asInstanceOf[h])
        IArray.concat[FieldEncoder[Cell]](IArray[FieldEncoder[Cell]](head), summonEncoders[t, Cell])

  /** The [[Encoder]] for one field.
    *
    * Delegates to [[macros.summonEncoderOrExplain]] so that a failure for an `Option` field keeps the compiler's own message and gains a
    * note under it, rather than being replaced by one.
    */
  private inline def encoderFor[H, Cell]: Encoder[H, Cell] = macros.summonEncoderOrExplain[H, Cell]
end DerivedRowEncoder
