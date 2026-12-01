package ox.fray

import org.pastalab.fray.core.observers.TimelineCoverageType
import org.pastalab.fray.core.randomness.ControlledRandomProvider
import org.pastalab.fray.core.scheduler.FestScheduler
import org.pastalab.fray.junit.plain.FrayInTestLauncher
import org.scalatest.flatspec.AnyFlatSpec
import ox.*

import java.util.concurrent.atomic.AtomicBoolean

class FrayScopeTest extends AnyFlatSpec:
  // https://github.com/softwaremill/ox/issues/552; Fray 0.9.3 does not find it, even with the Fest scheduler (https://github.com/cmu-pasta/fray/issues/451)
  it should "complete a scope only after a fork, which starts other forks, completes" in:
    FrayInTestLauncher.INSTANCE.launchFray(
      () =>
        setOxThreadFactory(FrayThreads.factory)
        val forkCompleted = new AtomicBoolean(false)

        unsupervised:
          forkUnsupervised:
            try for _ <- 1 to 3 do forkUnsupervised(()).discard
            catch case _: IllegalStateException => () // the scope is shutting down
            forkCompleted.set(true)
          .discard

        assert(forkCompleted.get(), "the scope completed, while a fork was still running")
      ,
      new FestScheduler(),
      new ControlledRandomProvider(),
      50000,
      600,
      false,
      TimelineCoverageType.RESOURCE_ORDERING,
      _ => kotlin.Unit.INSTANCE
    )
end FrayScopeTest
