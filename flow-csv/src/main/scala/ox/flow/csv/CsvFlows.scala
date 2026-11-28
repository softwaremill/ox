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

private[csv] def anyOf[T](b: Flow[(Header | CommentedHeader | NoHeader, Flow[T | Comment])]): AnyCsvFlow[T] = b
private[csv] def headedOf[T](b: Flow[(Header | CommentedHeader, Flow[T | Comment])]): HeadedCsvFlow[T] = b
private[csv] def plainOf[T](b: Flow[(Header | NoHeader, Flow[T])]): PlainCsvFlow[T] = b
private[csv] def plainHeadedOf[T](b: Flow[(Header, Flow[T])]): PlainHeadedCsvFlow[T] = b

/** The backing of an [[AnyCsvFlow]].
  *
  * The rows it carries are only valid while the element carrying them is being handled - see [[AnyCsvFlow.onData]]. Anything added
  * here that hands them out, or defers consuming them past the element's callback, reopens that hazard; the header beside them is an
  * ordinary value and is free of it.
  */
private[csv] def backingOf[T](c: AnyCsvFlow[T]): Flow[(Header | CommentedHeader | NoHeader, Flow[T | Comment])] = c

/** As [[backingOf]], at the narrower types: each knows more about its header, and that is what a printer of that shape needs. */
private[csv] def headedBackingOf[T](c: HeadedCsvFlow[T]): Flow[(Header | CommentedHeader, Flow[T | Comment])] = c
private[csv] def plainBackingOf[T](c: PlainCsvFlow[T]): Flow[(Header | NoHeader, Flow[T])] = c
private[csv] def plainHeadedBackingOf[T](c: PlainHeadedCsvFlow[T]): Flow[(Header, Flow[T])] = c

object AnyCsvFlow:
  /** A header of any kind, then the data rows, which may carry comments of their own. */
  def apply[T](header: Header | CommentedHeader | NoHeader, rows: Flow[T | Comment]): AnyCsvFlow[T] =
    anyOf(Flow.fromValues((header, rows)))

object HeadedCsvFlow:
  /** A header, then the data rows, which may carry comments of their own. */
  def apply[T](header: Header | CommentedHeader, rows: Flow[T | Comment]): HeadedCsvFlow[T] =
    headedOf(Flow.fromValues((header, rows)))

  /** Comments, then a header, then the data rows. With no comments the header stands alone. */
  def apply[T](comments: Seq[Comment], header: Header, rows: Flow[T | Comment]): HeadedCsvFlow[T] =
    apply(if comments.isEmpty then header else CommentedHeader(comments, header), rows)

object PlainCsvFlow:
  /** Data rows, with no header. */
  def apply[T](rows: Flow[T]): PlainCsvFlow[T] = plainOf(Flow.fromValues((NoHeader, rows)))

  /** Data rows under a header that may or may not be there. */
  def apply[T](header: Header | NoHeader, rows: Flow[T]): PlainCsvFlow[T] = plainOf(Flow.fromValues((header, rows)))

  /** Reads a loose flow as CSV: a leading [[Header]] becomes the header, everything else is data.
    *
    * Total - no shape of `Flow[Header | T]` is rejected. A first element that is not a header means the stream has none, and a later
    * [[Header]] is dropped rather than passed off as a data row, which is what makes this safe where a cast would not be.
    *
    * `f` is read as far as its first element to decide, then again for the rows, so it has to be re-runnable - the usual case for a
    * flow assembled in memory, which is what this is for. A parsed stream comes from the format instead.
    */
  def fromFlowFiltered[T](f: Flow[Header | T]): PlainCsvFlow[T] =
    plainOf:
      Flow.usingEmit: emit =>
        val header = f.take(1).runToList().headOption.collect { case h: Header => h }
        val rows = (if header.isDefined then f.drop(1) else f).collect { case t if !t.isInstanceOf[Header] => t.asInstanceOf[T] }
        emit((header.getOrElse(NoHeader), rows))

object PlainHeadedCsvFlow:
  /** A header, then the data rows. */
  def apply[T](header: Header, rows: Flow[T]): PlainHeadedCsvFlow[T] = plainHeadedOf(Flow.fromValues((header, rows)))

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
    plainHeadedOf:
      Flow.usingEmit: emit =>
        f.take(1).runToList().headOption match
          case None            => () // nothing at all: an empty headed stream, not a missing header
          case Some(h: Header) =>
            emit((h, f.drop(1).collect { case t if !t.isInstanceOf[Header] => t.asInstanceOf[T] }))
          case Some(_) => throw CsvException.FormatViolationException.MissingHeader()

extension [T](c: AnyCsvFlow[T])
  /** Transforms the header slot as a whole - the counterpart of [[onData]].
    *
    * The most general of the header operations, and the one the rest are defined by: `f` sees whether there is a header at all, so it
    * may drop one, add one where there was none, or rewrite its names and comments together.
    */
  def onHeader(f: (Header | CommentedHeader | NoHeader) => (Header | CommentedHeader | NoHeader)): AnyCsvFlow[T] =
    anyOf(backingOf(c).map((h, rows) => (f(h), rows)))

  /** Replaces the header's names, if there is one, leaving any comments before it alone. */
  def mapHeader(f: Header => Header): AnyCsvFlow[T] = c.onHeader:
    case h: Header          => f(h)
    case CommentedHeader(cm, h) => CommentedHeader(cm, f(h))
    case NoHeader           => NoHeader

  /** Replaces the comments that precede the header. With no header there are none, and the flow is unchanged. */
  def mapHeaderComments(f: Seq[Comment] => Seq[Comment]): AnyCsvFlow[T] = c.onHeader:
    case h: Header              => CommentedHeader(f(Nil), h)
    case CommentedHeader(cm, h) => CommentedHeader(f(cm), h)
    case NoHeader               => NoHeader

  /** Transforms the data rows as a whole. `f` is handed a description, so any [[Flow]] combinator is fair game, concurrent ones
    * included.
    *
    * The flow `f` receives draws from the parse that produced it, so it is only valid within the invocation of `f` - like the
    * [[ox.flow.FlowEmit]] of [[Flow.usingEmit]], it should not be stored or captured in a closure that outlives that call. Returning
    * it, transformed, is the intended use; running it afterwards finds the parse already torn down. Within `f` any thread may consume
    * it, including forks started there, as long as they finish before `f` returns.
    */
  def onData[U](f: Flow[T | Comment] => Flow[U | Comment]): AnyCsvFlow[U] =
    anyOf(backingOf(c).map((h, rows) => (h, f(rows))))

  /** Applies `f` to every data row, leaving any [[Comment]] among them alone. */
  def mapData[U](f: T => U): AnyCsvFlow[U] =
    c.onData(_.map {
      case cm: Comment     => cm
      case t: T @unchecked => f(t)
    })

  /** The comments before the header, then the header, then the data rows - the file's own order, so `zipWithIndex` counts lines. */
  def toFlow: Flow[Comment | Header | T] =
    backingOf(c)
      .flatMap: (header, rows) =>
        val head: Flow[Comment | Header | T] = header match
          case h: Header              => Flow.fromValues(h)
          case CommentedHeader(cm, h) => Flow.fromIterable(cm).concat(Flow.fromValues(h))
          case NoHeader               => Flow.empty
        head.concat(rows)

  /** The header, if there is one.
    *
    * Unlike the rows handed to [[onData]], what comes out here is an ordinary immutable value, read before it was emitted - it may be
    * kept and used for as long as you like. The rows of each element are drained so the parse still advances.
    */
  def takeHeader: Flow[Header | CommentedHeader | NoHeader] =
    backingOf(c).map((h, rows) => { rows.runDrain(); h })

  /** The data rows alone, with the header and its comments dropped. */
  def dropHeader: Flow[T | Comment] = backingOf(c).flatMap((_, rows) => rows)
end extension

extension [T](c: HeadedCsvFlow[T])
  /** As [[AnyCsvFlow.onHeader]], keeping the header's presence in the type: there is one either side, so `f` deals in the header
    * itself rather than admitting its absence. Use the [[AnyCsvFlow]] form, by widening, to drop it.
    */
  @targetName("onHeaderHeaded")
  def onHeader(f: (Header | CommentedHeader) => (Header | CommentedHeader)): HeadedCsvFlow[T] =
    headedOf(c.map((h, rows) => (f(h), rows)))

  /** As [[AnyCsvFlow.mapHeader]], keeping the header's presence in the type. */
  @targetName("mapHeaderHeaded")
  def mapHeader(f: Header => Header): HeadedCsvFlow[T] = c.onHeader:
    case h: Header              => f(h)
    case CommentedHeader(cm, h) => CommentedHeader(cm, f(h))

  /** As [[AnyCsvFlow.mapHeaderComments]], keeping the header's presence in the type. */
  @targetName("mapHeaderCommentsHeaded")
  def mapHeaderComments(f: Seq[Comment] => Seq[Comment]): HeadedCsvFlow[T] = c.onHeader:
    case h: Header              => CommentedHeader(f(Nil), h)
    case CommentedHeader(cm, h) => CommentedHeader(f(cm), h)

  /** As [[AnyCsvFlow.takeHeader]] - always there, so no [[NoHeader]]. */
  @targetName("takeHeaderHeaded")
  def takeHeader: Flow[Header | CommentedHeader] = c.map((h, rows) => { rows.runDrain(); h })

  /** As [[AnyCsvFlow.onData]], keeping the header's presence in the type. */
  @targetName("onDataHeaded")
  def onData[U](f: Flow[T | Comment] => Flow[U | Comment]): HeadedCsvFlow[U] =
    headedOf(c.map((h, rows) => (h, f(rows))))

  /** As [[AnyCsvFlow.mapData]], keeping the header's presence in the type. */
  @targetName("mapDataHeaded")
  def mapData[U](f: T => U): HeadedCsvFlow[U] =
    c.onData(_.map { case cm: Comment => cm; case t: T @unchecked => f(t) })
end extension

extension [T](c: PlainCsvFlow[T])
  /** As [[AnyCsvFlow.mapData]]; with no comment marker the rows are `T` alone, so `f` sees no [[Comment]]. */
  @targetName("mapDataPlain")
  def mapData[U](f: T => U): PlainCsvFlow[U] = plainOf(c.map((h, rows) => (h, rows.map(f))))

  /** As [[AnyCsvFlow.onData]], over rows that carry no comments. */
  @targetName("onDataPlain")
  def onData[U](f: Flow[T] => Flow[U]): PlainCsvFlow[U] = plainOf(c.map((h, rows) => (h, f(rows))))

  /** As [[AnyCsvFlow.onHeader]], keeping the absence of comments in the type: `f` neither receives nor may return any. */
  @targetName("onHeaderPlain")
  def onHeader(f: (Header | NoHeader) => (Header | NoHeader)): PlainCsvFlow[T] =
    plainOf(c.map((h, rows) => (f(h), rows)))

  /** As [[AnyCsvFlow.mapHeader]], keeping the absence of comments in the type. */
  @targetName("mapHeaderPlain")
  def mapHeader(f: Header => Header): PlainCsvFlow[T] = c.onHeader:
    case h: Header => f(h)
    case NoHeader  => NoHeader

  /** As [[AnyCsvFlow.takeHeader]], with no comments to carry. */
  @targetName("takeHeaderPlain")
  def takeHeader: Flow[Header | NoHeader] = c.map((h, rows) => { rows.runDrain(); h })

  /** The data rows alone - no [[Comment]] can be among them. */
  @targetName("dropHeaderPlain")
  def dropHeader: Flow[T] = c.flatMap((_, rows) => rows)

  /** The header first, if there is one, then the data rows. */
  @targetName("toFlowPlain")
  def toFlow: Flow[Header | T] =
    c.flatMap: (header, rows) =>
      header match
        case h: Header => rows.prepend(Flow.fromValues(h))
        case NoHeader  => rows
end extension

extension [T](c: PlainHeadedCsvFlow[T])
  /** As [[PlainCsvFlow.mapData]], keeping both narrowings. */
  @targetName("mapDataPlainHeaded")
  def mapData[U](f: T => U): PlainHeadedCsvFlow[U] =
    plainHeadedOf(c.map((h, rows) => (h, rows.map(f))))

  /** As [[PlainCsvFlow.onData]], keeping both narrowings. */
  @targetName("onDataPlainHeaded")
  def onData[U](f: Flow[T] => Flow[U]): PlainHeadedCsvFlow[U] =
    plainHeadedOf(c.map((h, rows) => (h, f(rows))))

  /** As [[AnyCsvFlow.onHeader]], keeping both narrowings. Declared here too: inheriting it from both [[PlainCsvFlow]] and
    * [[HeadedCsvFlow]] would be ambiguous.
    */
  @targetName("onHeaderPlainHeaded")
  def onHeader(f: Header => Header): PlainHeadedCsvFlow[T] = plainHeadedOf(c.map((h, rows) => (f(h), rows)))

  /** As [[AnyCsvFlow.takeHeader]], keeping both narrowings: always there, and with no comments. Declared here too, since inheriting it
    * from both [[PlainCsvFlow]] and [[HeadedCsvFlow]] would be ambiguous.
    */
  @targetName("takeHeaderPlainHeaded")
  def takeHeader: Flow[Header] = c.map((h, rows) => { rows.runDrain(); h })

  /** As [[HeadedCsvFlow.mapHeader]], keeping both narrowings. */
  @targetName("mapHeaderPlainHeaded")
  def mapHeader(f: Header => Header): PlainHeadedCsvFlow[T] = c.onHeader(f)

  /** The header, then the data rows. */
  @targetName("toFlowPlainHeaded")
  def toFlow: Flow[Header | T] = c.flatMap((h, rows) => rows.prepend(Flow.fromValues(h)))
end extension
