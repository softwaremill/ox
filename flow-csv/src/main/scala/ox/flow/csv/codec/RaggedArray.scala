package ox.flow.csv.codec

/** Marks a row whose width is not the target's. Never instantiated: it says what a decoder must be ready for, not what arrives. */
type Ragged

/** A row that may be narrower than the target's fields.
  *
  * `IArray[T] <: RaggedArray[T]` by union widening, so a decoder written to read a short row is accepted where a square one
  * arrives, and one written for a square row is refused where a short one may - which is what the settings marker it replaces
  * declared without checking. A length is not in the type, so nothing verifies that such a decoder really reads a short row; its
  * parameter says which it was written for.
  */
type RaggedArray[+T] = Ragged | IArray[T]

object RaggedArray:
  extension [T](row: RaggedArray[T])
    /** The cells. [[Ragged]] has no instances, so a row is always the array. */
    def unpack: IArray[T] = row match
      case cells: IArray[T] @unchecked => cells
      case _ => throw IllegalStateException("Ragged has no instances, so a row is always an IArray")
