package ox.flow.csv.internal

import ox.channels.{ChannelClosed, Source}

import java.io.Reader

/** Sent as the last element, when the flow producing the text fails. Unlike closing the channel with an error, the text sent before is
  * still received.
  */
private[csv] final case class UpstreamFailure(cause: Throwable)

/** Thrown by [[ChannelReader]] when the flow producing the text fails; the cause is rethrown as is, once out of the parser. */
private[csv] final class UpstreamException(cause: Throwable) extends RuntimeException(cause)

/** Reads the text elements received from `ch` as one continuous stream of characters. */
private[csv] class ChannelReader(ch: Source[String | UpstreamFailure]) extends Reader:
  private var buffer = ""
  private var bufferPos = 0
  private var done = false

  override def read(cbuf: Array[Char], off: Int, len: Int): Int =
    if len == 0 then 0
    else
      while bufferPos >= buffer.length && !done do
        ch.receiveOrClosed() match
          case ChannelClosed.Done     => done = true
          case e: ChannelClosed.Error => throw UpstreamException(e.reason)
          case UpstreamFailure(cause) => throw UpstreamException(cause)
          case s: String              =>
            buffer = s
            bufferPos = 0
      end while
      if done then -1
      else
        val n = math.min(len, buffer.length - bufferPos)
        buffer.getChars(bufferPos, bufferPos + n, cbuf, off)
        bufferPos += n
        n
    end if
  end read

  // the channel is owned by the scope that created it
  override def close(): Unit = ()
end ChannelReader
