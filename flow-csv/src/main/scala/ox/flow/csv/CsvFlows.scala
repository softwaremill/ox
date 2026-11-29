package ox.flow.csv

import ox.flow.Flow

import scala.annotation.targetName

/** A parsed CSV stream: the header, if the format admits one, beside the rows it was read with.
  *
  * The four types below are one backing narrowed along two axes - whether a header is always there, and whether comments can occur -
  * and the narrowings are ordinary subtyping on it. An operation returns the type it is declared on, so each declares the ones worth
  * preserving through a pipeline.
  *
  * They are closed on purpose. A `Flow` subtype would inherit `buffer` and the rest and widen on the first call, and the element they
  * carry is a pair whose rows are only valid while that element is being handled - see [[CsvFlow]], which keeps those rows inert
  * outside it. [[AnyCsvFlow.toFlow]] is the way out, flattening in file order so `zipWithIndex` counts lines.
  */
opaque type Transfomable[+T] = Flow[T]
opaque type AnyCsvFlow[+T]<:Transfomable[(Header | CommentedHeader | NoHeader, Flow[T | Comment])] = Flow[(Header | CommentedHeader | NoHeader, Flow[T | Comment])]

/** As [[AnyCsvFlow]], where a header is always there once the stream is non-empty. */
opaque type HeadedCsvFlow[+T] <: AnyCsvFlow[T] = Flow[(Header | CommentedHeader, Flow[T | Comment])]

/** As [[AnyCsvFlow]], where no comment can occur: neither before the header nor among the rows. */
opaque type PlainCsvFlow[+T] <: AnyCsvFlow[T] = Flow[(Header | NoHeader, Flow[T])]

/** As [[HeadedCsvFlow]] and [[PlainCsvFlow]] together: a header always, and no comments either side. */
opaque type PlainHeadedCsvFlow[+T] <: PlainCsvFlow[T] & HeadedCsvFlow[T] = Flow[(Header, Flow[T])]

private[csv] def plainOf[T](b: Flow[(Header | NoHeader, Flow[T])]): PlainCsvFlow[T] = b
private[csv] def plainHeadedOf[T](b: Flow[(Header, Flow[T])]): PlainHeadedCsvFlow[T] = b

/** The backing of an [[AnyCsvFlow]].
  *
  * The rows it carries are only valid while the element carrying them is being handled - see [[AnyCsvFlow.onData]]. Anything added
  * here that hands them out, or defers consuming them past the element's callback, reopens that hazard; the header beside them is an
  * ordinary value and is free of it.
  */

/** As [[backingOf]], at the narrower types: each knows more about its header, and that is what a printer of that shape needs. */
private[csv] def plainBackingOf[T](c: PlainCsvFlow[T]): Flow[(Header | NoHeader, Flow[T])] = c
private[csv] def plainHeadedBackingOf[T](c: PlainHeadedCsvFlow[T]): Flow[(Header, Flow[T])] = c

object AnyCsvFlow:
  /** A header of any kind, then the data rows, which may carry comments of their own. */
  def apply[T](header: Header | CommentedHeader | NoHeader, rows: Flow[T | Comment]): AnyCsvFlow[T] =
    Flow.fromValues((header, rows))

object HeadedCsvFlow:
  /** A header, then the data rows, which may carry comments of their own. */
  def apply[T](header: Header | CommentedHeader, rows: Flow[T | Comment]): HeadedCsvFlow[T] =
    Flow.fromValues((header, rows))

  /** Comments, then a header, then the data rows. With no comments the header stands alone. */
  def apply[T](comments: Seq[Comment], header: Header, rows: Flow[T | Comment]): HeadedCsvFlow[T] =
    apply(if comments.isEmpty then header else CommentedHeader(comments, header), rows)

object PlainCsvFlow:
  /** Data rows, with no header. */
  def apply[T](rows: Flow[T]): PlainCsvFlow[T] = (Flow.fromValues((NoHeader, rows)))

  /** Data rows under a header that may or may not be there. */
  def apply[T](header: Header | NoHeader, rows: Flow[T]): PlainCsvFlow[T] = (Flow.fromValues((header, rows)))

  /** Reads a loose flow as CSV: a leading [[Header]] becomes the header, everything else is data.
    *
    * Total - no shape of `Flow[Header | T]` is rejected. A first element that is not a header means the stream has none, and a later
    * [[Header]] is dropped rather than passed off as a data row, which is what makes this safe where a cast would not be.
    *
    * `f` is read as far as its first element to decide, then again for the rows, so it has to be re-runnable - the usual case for a
    * flow assembled in memory, which is what this is for. A parsed stream comes from the format instead.
    */
  def fromFlowFiltered[T](f: Flow[Header | T]): PlainCsvFlow[T] =
    Flow.usingEmit: emit =>
      val header = f.take(1).runToList().headOption.collect { case h: Header => h }
      val rows = (if header.isDefined then f.drop(1) else f).collect { case t if !t.isInstanceOf[Header] => t.asInstanceOf[T] }
      emit((header.getOrElse(NoHeader), rows))

object PlainHeadedCsvFlow:
  /** A header, then the data rows. */
  def apply[T](header: Header, rows: Flow[T]): PlainHeadedCsvFlow[T] = Flow.fromValues((header, rows))

  /** Reads a loose flow as a headed CSV stream: the first element must be the header, the rest are data rows.
    *
    * Unsafe because `Flow[Header | T]` admits shapes this type does not. A first element that is not a [[Header]] is a
    * [[CsvException.FormatViolationException.MissingHeader]], and a later [[Header]] is dropped as in
    * [[PlainCsvFlow.fromFlowFiltered]], which is the one to use where a header is optional.
    *
    * An empty `f` yields an empty stream - a headed stream with no content, not a missing header.
    *
    * @throws CsvException.FormatViolationException.MissingHeader
    *   if the first element is a data row rather than a header
    */
  def unsafeFromFlow[T](f: Flow[Header | T]): PlainHeadedCsvFlow[T] =
    Flow.usingEmit: emit =>
      f.take(1).runToList().headOption match
        case None            => () // nothing at all: an empty headed stream, not a missing header
        case Some(h: Header) =>
          emit((h, f.drop(1).collect { case t if !t.isInstanceOf[Header] => t.asInstanceOf[T] }))
        case Some(_) => throw CsvException.FormatViolationException.MissingHeader()

extension [T](c: AnyCsvFlow[T])
  /** Rewrites each pair - its header, its rows, or both - keeping the type it was called on.
    *
    * @note
    *   The rows are only valid while the pair carrying them is being handled, so `f` should return them transformed rather than let
    *   them out. Running them after `f` has returned finds the parse already torn down.
    */
  def transform(f: ((Header | CommentedHeader | NoHeader, Flow[T | Comment])) => (Header | CommentedHeader | NoHeader, Flow[T | Comment])): AnyCsvFlow[T] =
    c.map(f)

  /** The comments before the header, then the header, then the data rows - the file's own order, so `zipWithIndex` counts lines. */
  def toFlow: Flow[Comment | Header | T] =
    c
      .flatMap: (header, rows) =>
        val head: Flow[Comment | Header | T] = header match
          case h: Header              => Flow.fromValues(h)
          case CommentedHeader(cm, h) => Flow.fromIterable(cm).concat(Flow.fromValues(h))
          case NoHeader               => Flow.empty
        head.concat(rows)
end extension

extension [T](c: HeadedCsvFlow[T])
  /** As [[AnyCsvFlow.transform]], keeping the header's presence in the type. */
  @targetName("transformHeaded")
  def transform(f: ((Header | CommentedHeader, Flow[T | Comment])) => (Header | CommentedHeader, Flow[T | Comment])): HeadedCsvFlow[T] =
    c.map(f)

  /** As [[AnyCsvFlow.toFlow]], and there is always a header to come first, so none of the cases is empty. */
  @targetName("toFlowHeaded")
  def toFlow: Flow[Comment | Header | T] =
    c
      .flatMap: (header, rows) =>
        val head: Flow[Comment | Header | T] = header match
          case h: Header              => Flow.fromValues(h)
          case CommentedHeader(cm, h) => Flow.fromIterable(cm).concat(Flow.fromValues(h))
        head.concat(rows)
end extension

extension [T](c: PlainCsvFlow[T])
  /** As [[AnyCsvFlow.transform]], over a stream that carries no comments. */
  @targetName("transformPlain")
  def transform(f: ((Header | NoHeader, Flow[T])) => (Header | NoHeader, Flow[T])): PlainCsvFlow[T] =
    c.map(f)

  /** The header first, if there is one, then the data rows - no [[Comment]] can be among them. */
  @targetName("toFlowPlain")
  def toFlow: Flow[Header | T] =
    c.flatMap: (header, rows) =>
      header match
        case h: Header => rows.prepend(Flow.fromValues(h))
        case NoHeader  => rows
end extension

extension [T](c: PlainHeadedCsvFlow[T])
  /** As [[AnyCsvFlow.transform]], keeping both narrowings. */
  @targetName("transformPlainHeaded")
  def transform(f: ((Header, Flow[T])) => (Header, Flow[T])): PlainHeadedCsvFlow[T] =
    c.map(f)

  /** The header, then the data rows. */
  @targetName("toFlowPlainHeaded")
  def toFlow: Flow[Header | T] = c.flatMap((h, rows) => rows.prepend(Flow.fromValues(h)))
end extension
