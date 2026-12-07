package ox.flow.csv

import ox.Ox
import ox.flow.{Flow, FlowEmit, FlowStage}

import scala.annotation.targetName

/** The headed shape, reified as our own final class.
  *
  * A class rather than a bare `Flow` of pairs because the two shapes have to be told apart at runtime and erasure leaves
  * nothing to test when both are a `Flow`: a headed flow and a headless one would answer the same. This is the only arm that
  * needs a class - the headless shape is a plain `Flow[D]`, so it is the fallthrough of any such test.
  */
final class HeadedFlowImpl[+H, +D] private[csv] (val underlying: Flow[(H, Flow[D])])
    extends Flow[(H, Flow[D])](
      new FlowStage[(H, Flow[D])]:
        def run(emit: FlowEmit[(H, Flow[D])]): Unit = underlying.runToEmit(emit)
    )

/** A parse whose first record is the column names. */
opaque type HeadedCsvFlow[+H, +D]  = HeadedFlowImpl[H, D]

/** A parse of data alone.
  *
  * An alias, not an opaque type: a dialect that emits no header has nothing to wrap, so what it yields is a `Flow[D]` with
  * every combinator already on it. Nothing has to be unwrapped to use one.
  */
type HeadlessCsvFlow[+D] = Flow[D]

/** A parse of a dialect that does not say whether the first record is the column names.
  *
  * Opaque over the union, so the arms cannot be told apart from outside: a `match` on one answers for whichever case is
  * written first, and the dialect's not knowing is not an answer. What a user can do with one is resolve it - and the
  * resolver is what makes the choice visible in their own source.
  *
  * Its bound is the union, so it is below both arms and a printer of either accepts it.
  */
opaque type UndecidedCsvFlow[+H, +D] <: HeadedCsvFlow[H, D] | HeadlessCsvFlow[D] =
  HeadedCsvFlow[H, D] | HeadlessCsvFlow[D]

object HeadedCsvFlow:
  def apply[H, D](header: H, data: Flow[D]): HeadedCsvFlow[H, D] =
    HeadedFlowImpl(Flow.fromValues((header, data)))

  private[csv] def wrap[H, D](f: HeadedFlowImpl[H, D]): HeadedCsvFlow[H, D] = f

  private[csv] def underlying[H, D](f: HeadedCsvFlow[H, D]): Flow[(H, Flow[D])] = f.underlying

  /** The same shape with both halves mapped, the names by `h` and each record by `d`.
    *
    * Stays inside the flow, so nothing is run and the inner flow is never taken out of the element carrying it.
    */
  def mapBoth[H, D, H2, D2](f: HeadedCsvFlow[H, D])(h: H => H2, d: D => D2): HeadedCsvFlow[H2, D2] =
    HeadedFlowImpl(f.underlying.map((header, rows) => (h(header), rows.map(d))))

  extension [H, D](f: HeadedCsvFlow[H, D])
    /** Hands `use` the names and the records that follow them.
      *
      * A callback and not two accessors: the pair is carried by the flow rather than held beside it, so reaching the names
      * means running it, and the records are only valid while the element carrying them is being handled. Taking the inner
      * flow out of `use` leaves it to be read after its element has passed, which trims it or fails - that is the shape
      * this form exists to prevent.
      */
    def use[R](f2: (H, Flow[D]) => R)(using Ox): R =
      val (header, rows) = f.underlying.runLast()
      f2(header, rows)

    /** The names first, then the records - the file's own order, at the cost of the two no longer being told apart. */
    @targetName("toFlowHeaded")
    def toFlow: Flow[H | D] = f.underlying.flatMap((h, rows) => rows.prepend(Flow.fromValues(h)))
end HeadedCsvFlow

object UndecidedCsvFlow:
  /** The first record is data: the dialect emits no names. */
  def fromData[H, D](data: Flow[D]): UndecidedCsvFlow[H, D] = data

  /** The first record is the column names. */
  def fromHeaded[H, D](header: H, data: Flow[D]): UndecidedCsvFlow[H, D] = HeadedCsvFlow(header, data)

  extension [H, D](f: UndecidedCsvFlow[H, D])
    /** Reads every record as data, the first one included.
      *
      * Where the dialect did split a first record off, it is put back: deciding it is not the names means it is a record like
      * any other, and dropping it here would lose a row the file holds.
      */
    def asData: HeadlessCsvFlow[D] = f match
      case h: HeadedFlowImpl[H @unchecked, D @unchecked] =>
        h.underlying.flatMap((header, rows) => rows.prepend(Flow.fromValues(header))).asInstanceOf[Flow[D]]
      case d: Flow[D @unchecked] => d

    /** Reads the first record as the column names, `decode` saying what they are.
      *
      * Splitting a record off a flow runs it, which is why this asks for a scope. Where the dialect already split one, the
      * scope is not used and the header is the one it found.
      */
    def asHeaded(decode: D => H)(using Ox): HeadedCsvFlow[H, D] = f match
      case h: HeadedFlowImpl[H @unchecked, D @unchecked] => h
      case d: Flow[D @unchecked] =>
        val ch = d.runToChannel()
        HeadedCsvFlow(decode(ch.receive()), Flow.fromSource(ch))
end UndecidedCsvFlow
