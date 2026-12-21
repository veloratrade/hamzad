package top.niunaijun.blackbox.core;

/**
 * MultiClone: the engine server process (":black") could not be asked. Thrown by the strict
 * query methods so callers never mistake an unreachable server for "no copies".
 */
public class EngineServerException extends IllegalStateException {
    public EngineServerException(String message) {
        super(message);
    }

    public EngineServerException(String message, Throwable cause) {
        super(message, cause);
    }
}
