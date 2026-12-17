package at.esoren.vystormveins;

import org.mockito.stubbing.Answer;
import static org.mockito.Mockito.*;

/** Builds a runtime with a separate Bukkit owner for isolated tests on any thread. Internal, not API. */
public final class RuntimeFixture {
    /** Internal, not API. */
    public static VeinsRuntime create() { return create(RETURNS_DEFAULTS); }

    /** Internal, not API. */
    public static VeinsRuntime create(Answer<?> answer) {
        VeinsPlugin owner = mock(VeinsPlugin.class, answer == RETURNS_DEEP_STUBS ? answer : RETURNS_DEFAULTS);
        return mock(VeinsRuntime.class, withSettings().useConstructor(owner).defaultAnswer(answer));
    }
}
