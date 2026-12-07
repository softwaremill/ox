package ox.flow.csv

import ox.{Ox, unsupervised}
import ox.flow.{Flow, FlowEmit, FlowStage}

import scala.annotation.targetName
import UndecidedCsvFlow.asDataOnly
import UndecidedCsvFlow.asHeaded

/** CSV flow shape that assumes header as first record
 *  can be [[Flow.empty]] or contain one [[H]] followed by arbitrary number of [[D]]
 * */
opaque type HeadedCsvFlow[+H, +D] = HeadedCsvFlow.Impl[H, D]

/** CSV flow shape that assumes no header, can be empty or contain arbitrary number of [[D]]*/
type DataOnlyCsvFlow[+D] = Flow[D]
/** CSV flow shape that neither assumes header as first record nor data only, decision can be made by calling [[asData]] or [[asHeaded]]*/
opaque type UndecidedCsvFlow[+T] <: HeadedCsvFlow[T, T] | DataOnlyCsvFlow[T] =
  HeadedCsvFlow[T, T] | DataOnlyCsvFlow[T]

object HeadedCsvFlow:
  def apply[H, D](header: H, data: Flow[D]): HeadedCsvFlow[H, D] =
    Impl(Flow.fromValues((header, data)))

  private[csv] def wrap[H, D](f: Impl[H, D]): HeadedCsvFlow[H, D] = f

  private[csv] def unsafeValue[H, D](f: HeadedCsvFlow[H, D]): Flow[(H, Flow[D])] = f.underlying

  extension [H, D](f: HeadedCsvFlow[H, D])

    /** The names and the records that follow them, replaced by what `g` answers with.
      *
      * Stays inside the flow, so nothing is run and the inner flow is never taken out of the element carrying it: `g` is
      * handed the pair where it is valid and what it returns goes back in the same place. Mapping each half is the common
      * case and is `g` ignoring the other, but the pair is what is passed, so the names can decide what becomes of the
      * records - naming them, reordering by them, dropping rows against them - which no pair of independent functions can.
      */
    def transform[H2, D2](g: (H, Flow[D]) => (H2, Flow[D2])): HeadedCsvFlow[H2, D2] =
      Impl(f.underlying.map((header, rows) => g(header, rows)))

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

  private[csv] def fromData[T](data: Flow[T]): UndecidedCsvFlow[T] = data

  private[csv] def fromHeaded[T](header: T, data: Flow[T]): UndecidedCsvFlow[T] = HeadedCsvFlow(header, data)

  extension [T](f: UndecidedCsvFlow[T])
    /** Interprets this [[UndecidedCsvFlow]] as [[DataOnlyCsvFlow]] */
    def asDataOnly: DataOnlyCsvFlow[T] = f match
      case h: HeadedCsvFlow.Impl[T @unchecked, T @unchecked] =>
        h.underlying.flatMap((header, rows) => rows.prepend(Flow.fromValues(header)))
      case d: Flow[T @unchecked] => d
      
    /** Interprets this [[UndecidedCsvFlow]] as [[HeadedCsvFlow]], by supplying [[onFirst]] that is applied on first record*/
    def asHeaded[H](onFirst: T => H): HeadedCsvFlow[H, T] = f match
      // already split: the record is the one the parse set aside, and `onFirst` says what to read it as
      case h: HeadedCsvFlow.Impl[T @unchecked, T @unchecked] =>
        HeadedCsvFlow.wrap(HeadedCsvFlow.Impl(h.underlying.map((first, rows) => (onFirst(first), rows))))
      case d: Flow[T @unchecked] =>
        HeadedCsvFlow.wrap(
          HeadedCsvFlow.Impl(
            Flow.usingEmit: emit =>
              unsupervised:
                val ch = d.runToChannel()
                ch.receiveOrClosed() match
                  // no first record, so no header and no pair: an empty source stays empty
                  case _: ox.channels.ChannelClosed => ()
                  case first: T @unchecked          => emit((onFirst(first), Flow.fromSource(ch)))
          )
        )
end UndecidedCsvFlow
