package ox.flow.csv

import ox.{Ox, unsupervised}
import ox.flow.{Flow, FlowEmit, FlowStage}

import scala.annotation.targetName

/** CSV flow shape that assumes header as first record*/
opaque type HeadedCsvFlow[+H, +D] = HeadedCsvFlow.Impl[H, D]

/** CSV flow shape that assumes no header, only data records */
type DataOnlyCsvFlow[+D] = Flow[D]
/** CSV flow shape that neither assumes header as first record nor data only, its undefined and its up to user to interpret first record meaning*/
opaque type UndecidedCsvFlow[+T] <: HeadedCsvFlow[T, T] | DataOnlyCsvFlow[T] =
  HeadedCsvFlow[T, T] | DataOnlyCsvFlow[T]

object HeadedCsvFlow:
  def apply[H, D](header: H, data: Flow[D]): HeadedCsvFlow[H, D] =
    Impl(Flow.fromValues((header, data)))

  private[csv] def wrap[H, D](f: Impl[H, D]): HeadedCsvFlow[H, D] = f

  private[csv] def unsafeValue[H, D](f: HeadedCsvFlow[H, D]): Flow[(H, Flow[D])] = f.underlying

  /** The names and the records that follow them, replaced by what `g` answers with.
    *
    * Stays inside the flow, so nothing is run and the inner flow is never taken out of the element carrying it: `g` is
    * handed the pair where it is valid and what it returns goes back in the same place. Mapping each half is the common
    * case and is `g` ignoring the other, but the pair is what is passed, so the names can decide what becomes of the
    * records - naming them, reordering by them, dropping rows against them - which no pair of independent functions can.
    */
  def transform[H, D, H2, D2](f: HeadedCsvFlow[H, D])(g: (H, Flow[D]) => (H2, Flow[D2])): HeadedCsvFlow[H2, D2] =
    Impl(f.underlying.map((header, rows) => g(header, rows)))

  extension [H, D](f: HeadedCsvFlow[H, D])

    /** The names first, then the records - the file's own order, at the cost of the two no longer being told apart. */
    @targetName("toFlowHeaded")
    def toFlow: Flow[H | D] = f.underlying.flatMap((h, rows) => rows.prepend(Flow.fromValues(h)))
    
  //exists so that we can pattern match it on PrinterFormat  
  private[csv] final class Impl[+H, +D] private[csv](val underlying: Flow[(H, Flow[D])]) extends Flow[(H, Flow[D])](
    new FlowStage[(H, Flow[D])]:
      def run(emit: FlowEmit[(H, Flow[D])]): Unit = underlying.runToEmit(emit)
    )
end HeadedCsvFlow

object UndecidedCsvFlow:
  /** The first record is data: the dialect emits no names.
    *
    * Not for callers: an undecided shape is what a parse of an undecided dialect yields, and building one by hand would be
    * declaring a question open that the builder already knows the answer to.
    */
  private[csv] def fromData[T](data: Flow[T]): UndecidedCsvFlow[T] = data

  /** The first record is the column names. Not for callers, as [[fromData]] is not. */
  private[csv] def fromHeaded[T](header: T, data: Flow[T]): UndecidedCsvFlow[T] = HeadedCsvFlow(header, data)

  extension [T](f: UndecidedCsvFlow[T])
    /** Reads every record as data, the first one included.
      *
      * Where the dialect did split a first record off, it is put back: deciding it is not the names means it is a record like
      * any other, and dropping it here would lose a row the file holds.
      */
    def asData: DataOnlyCsvFlow[T] = f match
      case h: HeadedCsvFlow.Impl[T @unchecked, T @unchecked] =>
        h.underlying.flatMap((header, rows) => rows.prepend(Flow.fromValues(header)))
      case d: Flow[T @unchecked] => d

    /** Reads the first record as the column names.
      *
      * Nothing is decoded on the way: at this layer the names are the cells they were read as, the same type as a row,
      * which is what makes the question open in the first place. Turning them into something else - matching them against
      * a target's fields, building a decoder from them - is the caller's own step, done on what this hands back.
      *
      * Stays a description: the record is split off when what comes back is run, not here. The scope that pulls it is
      * opened inside that run - `unsupervised`\'s body is on the calling thread, so emitting from it is allowed, while the
      * flow being split is run in a fork by `runToChannel` - which is how a record can be taken off the front without
      * this asking the caller for a scope of their own. Where the dialect already split one, there is nothing to run and
      * the record is the one it found.
      */
    def asHeaded: HeadedCsvFlow[T, T] = f match
      case h: HeadedCsvFlow.Impl[T @unchecked, T @unchecked] => h
      case d: Flow[T @unchecked] =>
        HeadedCsvFlow.wrap(
          HeadedCsvFlow.Impl(
            Flow.usingEmit: emit =>
              unsupervised:
                val ch = d.runToChannel()
                ch.receiveOrClosed() match
                  case _: ox.channels.ChannelClosed => ()
                  case first: T @unchecked          => emit((first, Flow.fromSource(ch)))
          )
        )
end UndecidedCsvFlow
