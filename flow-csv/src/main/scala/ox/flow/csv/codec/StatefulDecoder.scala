package ox.flow.csv.codec

import ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException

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
  /** What this reader was built from. */
  def state: S

  /** Reads one record of the file that state came from. */
  def decodeRow(row: In): Out

/** The column names of one file, as the state a reader is built from. */
opaque type Headers[+Cell] = Row[Cell]

object Headers:
  def apply[Cell](names: Row[Cell]): Headers[Cell] = names
  extension [Cell](h: Headers[Cell])
    /** The names, in the order the file carries them. */
    def names: Row[Cell] = h


/** A reader built from one file's column names, reading records of that file.
  *
  * The header case of [[StatefulDecoder]], named because it is the one this library derives. The names are read once and
  * what follows from them is worked out once, which a decoder handed them beside each record could not do.
  */
type HeaderBoundDecoder[Cell, +Out] = StatefulDecoder[Headers[Cell], Row[Cell], Out]

/** Builds a [[HeaderBoundDecoder]] once the file's column names are known. */
type BuildHeaderBoundDecoder[Cell, +Out] = BuildStatefulDecoder[Headers[Cell], Row[Cell], Out]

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
