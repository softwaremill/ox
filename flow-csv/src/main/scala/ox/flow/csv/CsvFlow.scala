package ox.flow.csv

import ox.flow.csv.codec.RawRow
import ox.flow.csv.format.internal.macros.fieldLabels
import ox.{ unsupervised}
import ox.flow.{Flow, FlowEmit, FlowStage}

import scala.deriving.Mirror.ProductOf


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

    def transform[H2, D2](g: (H, Flow[D]) => (H2, Flow[D2])): HeadedCsvFlow[H2, D2] =
      Impl(f.underlying.map((header, rows) => g(header, rows)))

    def dropHeader: DataOnlyCsvFlow[D] = f.underlying.flatMap(_._2)
    def toFlow: Flow[H | D] = f.underlying.flatMap((h, rows) => rows.prepend(Flow.fromValues(h)))
    private[csv] def unsafeValue: Flow[(H, Flow[D])] = f.underlying

  //exists so that we can pattern match it on PrinterFormat
  private[csv] final class Impl[+H, +D] private[csv](val underlying: Flow[(H, Flow[D])]) extends Flow[(H, Flow[D])](
    new FlowStage[(H, Flow[D])]:
      def run(emit: FlowEmit[(H, Flow[D])]): Unit = underlying.runToEmit(emit)
    )
end HeadedCsvFlow

extension [D](f: DataOnlyCsvFlow[D])
  inline def prependTypeHeader(using ProductOf[D]): HeadedCsvFlow[RawRow[String], D] = HeadedCsvFlow.apply(RawRow.NonEmpty.unsafe(IArray.from(fieldLabels[D])), f)
  def prependHeader[H](header: H): HeadedCsvFlow[H, D] = HeadedCsvFlow.apply(header, f)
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
  def forceHeadlessShape: DataOnlyCsvFlow[D] = f.toFlow
