package ox.flow.csv

import ox.{Ox, unsupervised}
import ox.flow.{Flow, FlowEmit, FlowStage}

import scala.annotation.targetName


/** CSV flow shape that assumes header as first record
 *  can be [[Flow.empty]] or contain one [[H]] followed by arbitrary number of [[D]]
 * */
opaque type HeadedCsvFlow[+H, +D] = HeadedCsvFlow.Impl[H, D]

/** CSV flow shape that assumes no header, can be empty or contain arbitrary number of [[D]]*/
type DataOnlyCsvFlow[+D] = Flow[D]
object HeadedCsvFlow:
  def apply[H, D](header: H, data: Flow[D]): HeadedCsvFlow[H, D] =
    Impl(Flow.fromValues((header, data)))

  private[csv] def wrap[H, D](f: Impl[H, D]): HeadedCsvFlow[H, D] = f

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
    private[csv] def unsafeValue: Flow[(H, Flow[D])] = f.underlying

  //exists so that we can pattern match it on PrinterFormat
  private[csv] final class Impl[+H, +D] private[csv](val underlying: Flow[(H, Flow[D])]) extends Flow[(H, Flow[D])](
    new FlowStage[(H, Flow[D])]:
      def run(emit: FlowEmit[(H, Flow[D])]): Unit = underlying.runToEmit(emit)
    )
end HeadedCsvFlow

/** States that this flow's first element is the column names, so that what follows is read as records of a file that had a
  * header.
  *
  * An assertion, not an observation - nothing about a flow says whether its first element is a header - which is what `force`
  * names. Where the flow came from a parse, say it on the format instead: [[ox.flow.csv.format.ParserFormat.forceHeaded]]
  * splits the record off inside the parse, needs no channel, and states it once rather than at every use.
  *
  * The split costs a fork and a channel: a flow is a description, so taking its first element apart means running it. Safe
  * nonetheless - the channel is opened and consumed here, and the result is a [[HeadedCsvFlow]], whose operations keep the
  * records inside the element carrying them.
  *
  * An empty flow has no first element and so no header: the result is empty, which is not the same as a header with no
  * records after it.
  */
extension [D](f: Flow[D])
  def forceHeadedShape: HeadedCsvFlow[D, D] =
    HeadedCsvFlow.wrap(
      HeadedCsvFlow.Impl(
        Flow.usingEmit: emit =>
          unsupervised:
            val ch = f.runToChannel()
            ch.receiveOrClosed() match
              case _: ox.channels.ChannelClosed => ()
              case first: D @unchecked          => emit((first, Flow.fromSource(ch)))
      )
    )

extension [D](f: HeadedCsvFlow[D, D])
  /** The names and the records as one flow, in the file's own order, the two no longer told apart. */
  def forceHeadlessShape: DataOnlyCsvFlow[D] = f.toFlow
