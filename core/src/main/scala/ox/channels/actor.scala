package ox.channels

import ox.*

import java.util.concurrent.CompletableFuture
import scala.util.control.NonFatal

object Actor:
  /** Creates a new actor, that is a fork in the current concurrency scope, which protects a mutable resource (`logic`) and executes
    * invocations on it serially, one after another. It is guaranteed that `logic` will be accessed by at most one thread at a time. The
    * methods of `logic: T` define the actor's interface (the messages that can be "sent to the actor").
    *
    * Invocations can be scheduled using the returned `ActorRef`. When an invocation is an [[ActorRef.ask]], any non-fatal exceptions are
    * propagated to the caller, and the actor continues. Fatal exceptions, or exceptions that occur during [[ActorRef.tell]] invocations,
    * cause the actor's channel to be closed with an error, and are propagated to the enclosing scope.
    *
    * The actor can be stopped before its scope ends using [[ActorRef.close]].
    *
    * The actor's mailbox (incoming channel) will have a capacity as specified by the [[BufferCapacity]] in scope.
    *
    * @param close
    *   An optional callback that will be called uninterruptedly before the actor closes.
    */
  def create[T](logic: T, close: Option[T => Unit] = None)(using ox: Ox, sc: BufferCapacity): ActorRef[T] =
    val c = BufferCapacity.newChannel[T => Unit]
    val terminated = new CompletableFuture[Unit]()
    def runCloseCallback(): Unit = close.foreach(c => uninterruptible(c(logic)))
    forkDiscard {
      try
        try
          repeatWhile {
            c.receiveOrDone() match
              case ChannelClosed.Done        => false
              case m: (T => Unit) @unchecked => m(logic); true
          }
        catch
          case t: Throwable =>
            c.errorOrClosed(t).discard
            try runCloseCallback()
            catch case t2: Throwable => t.addSuppressed(t2)
            throw t
        end try
        runCloseCallback()
        terminated.complete(()).discard
      catch
        case t: Throwable =>
          // the scope's body might complete before this exception reaches the scope, which then ignores it; hence `close()` rethrows it
          terminated.completeExceptionally(t).discard
          throw t
    }
    ActorRef(c, terminated)
  end create

  /** Creates a new actor, that is a fork in the current concurrency scope, which holds a value of type `S`, starting with `initial`. The
    * value is replaced by functions passed to [[StatefulActorRef.ask]] or [[StatefulActorRef.tell]], which are run serially, one after
    * another, on the actor's thread.
    *
    * Each function runs exactly once, so it may have side effects (e.g. I/O, or sending invocations to other actors). `S` should be
    * immutable, as it's passed to and returned by these functions.
    *
    * If a function throws, the state is left unchanged. See [[StatefulActorRef.ask]] and [[StatefulActorRef.tell]] for how exceptions are
    * propagated.
    *
    * The actor's mailbox (incoming channel) will have a capacity as specified by the [[BufferCapacity]] in scope.
    */
  def stateful[S](initial: S)(using Ox, BufferCapacity): StatefulActorRef[S] = StatefulActorRef(create(StateHolder(initial)))
end Actor

class ActorRef[T] private[channels] (c: Sink[T => Unit], terminated: CompletableFuture[Unit]):
  /** Creates a reference which sends invocations to `c`, for mailboxes whose receiving side is managed by the caller. Use [[Actor.create]]
    * to create an actor along with its reference.
    */
  def this(c: Sink[T => Unit]) = this(c, CompletableFuture.completedFuture(()))

  /** Send an invocation to the actor and await for the result.
    *
    * The `f` function should be an invocation of a method on `T` and should not directly or indirectly return the `T` value, as this might
    * expose the actor's internal mutable state to other threads.
    *
    * Any non-fatal exceptions thrown by `f` will be propagated to the caller and the actor will continue processing other invocations.
    * Fatal exceptions will be propagated to the actor's enclosing scope, and the actor will close.
    *
    * @throws ChannelClosedException
    *   If the actor is closed: [[ChannelClosedException.Done]] once [[close]] was called (even if the actor failed afterwards),
    *   [[ChannelClosedException.Error]] if the actor's scope ended, or the actor failed, before that.
    */
  def ask[U](f: T => U): U =
    val cf = new CompletableFuture[U]()
    c.send { t =>
      try cf.complete(f(t)).discard
      catch
        case NonFatal(e) =>
          // since this is an ask, only propagating the exception to the caller, not to the scope
          cf.completeExceptionally(e).discard
        case t: Throwable =>
          // fatal exceptions are propagated to the scope (e.g. InterruptedException)
          cf.completeExceptionally(t).discard
          throw t
    }
    unwrapExecutionException(cf.get())
  end ask

  /** Send an invocation to the actor that should be processed in the background (fire-and-forget). Might block until there's enough space
    * in the actor's mailbox (incoming channel).
    *
    * Any exceptions thrown by `f` will be propagated to the actor's enclosing scope, and the actor will close.
    *
    * @throws ChannelClosedException
    *   If the actor is closed.
    */
  def tell(f: T => Unit): Unit = c.send(f)

  /** Stops the actor: invocations sent afterwards throw a [[ChannelClosedException.Done]]. Invocations which are already in the mailbox are
    * processed, then the actor's close callback is run, and the actor's fork completes, without affecting the enclosing scope. Blocks until
    * this is done.
    *
    * Can be called many times, but not from within the actor's logic or its close callback (this deadlocks). If the actor is already closed
    * (e.g. its scope ended, or `close` was called before), waits until it terminates, without throwing.
    *
    * Non-fatal exceptions thrown by [[ask]] invocations processed while closing are propagated to their callers only. If the actor fails
    * while closing (a [[tell]] invocation or the close callback throws, or the actor is interrupted), the exception is propagated to the
    * enclosing scope, and rethrown by this method.
    *
    * For a reference created directly from a mailbox (not using [[Actor.create]]), only marks the mailbox as done, and returns immediately.
    * Processing the invocations which remain in the mailbox is up to its receiver.
    */
  def close(): Unit =
    c.doneOrClosed() match
      case _: ChannelClosed => terminated.exceptionally(_ => ()).get()
      case ()               => unwrapExecutionException(terminated.get())
end ActorRef

/** A reference to an actor created using [[Actor.stateful]], holding a value of type `S`. */
class StatefulActorRef[S] private[channels] (ref: ActorRef[StateHolder[S]]):
  /** Replaces the actor's state with the first element of the pair returned by `f`, and returns the second element. Blocks until `f` is
    * processed.
    *
    * If `f` throws, the state is unchanged. Non-fatal exceptions are propagated to the caller, and the actor continues processing other
    * invocations. Fatal exceptions will be propagated to the actor's enclosing scope, and the actor will close.
    *
    * @throws ChannelClosedException
    *   If the actor is closed, see [[ActorRef.ask]].
    */
  def ask[U](f: S => (S, U)): U = ref.ask(_.modify(f))

  /** Replaces the actor's state with the result of `f`, in the background (fire-and-forget). Might block until there's enough space in the
    * actor's mailbox.
    *
    * If `f` throws, the exception is propagated to the actor's enclosing scope, and the actor will close.
    *
    * @throws ChannelClosedException
    *   If the actor is closed.
    */
  def tell(f: S => S): Unit = ref.tell(_.modify(s => (f(s), ())))

  /** Stops the actor, after processing the invocations which are already in the mailbox. See [[ActorRef.close]]. */
  def close(): Unit = ref.close()
end StatefulActorRef

/** Accessed only from the actor's thread. */
private[channels] class StateHolder[S](private var state: S):
  def modify[U](f: S => (S, U)): U =
    val (next, result) = f(state)
    state = next
    result
