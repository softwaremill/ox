package ox.flow.csv.codec


/** Reads records, carrying what it was built from.
  *
  * Not a [[RowDecoder]], and deliberately so: what it reads is records of the file its state came from and of no other, since
  * where a column sits is a fact about that file's header. A type of its own is what keeps it from being passed where a
  * decoder of any row is wanted, which it would silently misread.
  *
  * `S` is that state, exposed rather than only asserted - the column names for a reader built from a header, something else
  * for one built from something else. `S` and `Cell` are invariant because the state comes out where the records go in, and a
  * reader bound to one file substitutes for no other anyway.
  */
trait StatefulDecoder[+S, -In, +Out]:
  /** What this decoder was built from. */
  def state: S

  /** Reads one record of the file that state came from. */
  def decodeRow(row: In): Out

/** A reader built from one file's column names, reading records of that file.
  *
  * The header case of [[StatefulDecoder]], named because it is the one this library derives. The names are read once and
  * what follows from them is worked out once, which a decoder handed them beside each record could not do.
  */
type HeaderBoundDecoder[In, +Out] = StatefulDecoder[In, In, Out]

/** Builds a [[HeaderBoundDecoder]] once the file's column names are known. */
type BuildHeaderBoundDecoder[In, +Out] = BuildStatefulDecoder[In, In, Out]

/** Builds a reader once the file's column names are known.
  *
  * Two phases rather than one, because the header arrives once and the records many times: whatever follows from the names -
  * where each field's cell sits, which fields the file does not carry - is worked out in [[build]] and every record is then
  * read through it. A decoder handed the names beside each record has nowhere to keep that and redoes it per row.
  *
  * Writing one is writing a function that returns a function, and where the outer one does nothing the cost is only that
  * shape: closing over the header and looking names up per record is as easy here as anywhere. What this adds is that the
  * work can be lifted above the inner function, and that per-file state - a counter, a cache - has a scope to live in.
  */
trait BuildStatefulDecoder[S, -In, +Out]:
  /** A reader for the records that `state` describes. Called once per file. */
  def build(state: S): StatefulDecoder[S, In, Out]

object BuildStatefulDecoder:
  /** The derived decoder, found where a builder is asked for.
    *
    * The same derivation [[RowDecoder.derived]] provides, through its other face. It is repeated here because implicit
    * search looks in the companion of the type asked for, and [[BuildHeaderBoundDecoder]] is an alias whose companion is
    * this one - so a caller summoning a builder would otherwise have to import the decoder's given by hand.
    *
    * Two givens rather than one promising both: a decoder that was also a builder would make every search for a decoder
    * solve `In` against the builder's parameters too, which constrains it less than the decoder alone does.
    */
  inline given derived: [In, T] => (mir: scala.deriving.Mirror.ProductOf[T])
      => BuildHeaderBoundDecoder[In, Either[ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException, T]] =
    internal.DerivedRowDecoder.deriveFor[In, T]
end BuildStatefulDecoder
