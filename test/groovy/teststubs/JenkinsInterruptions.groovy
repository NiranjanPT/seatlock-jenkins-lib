package teststubs

/*
 * Stand-ins for Jenkins' interruption types, for the prodApproval tests. The step recognises them by the END of their
 * class names, so these mirror the real names:
 *   org.jenkinsci.plugins.workflow.steps.FlowInterruptedException
 *   org.jenkinsci.plugins.workflow.steps.TimeoutStepExecution$ExceededTimeout   (the timeout step expired)
 *   org.jenkinsci.plugins.workflow.support.steps.input.Rejection               (Abort clicked on the input prompt)
 *   jenkins.model.CauseOfInterruption$UserInterruption                         (the whole build was aborted)
 */
class FlowInterruptedException extends Exception {
    final List causes
    FlowInterruptedException(List causes) { this.causes = causes }
}

class TimeoutStepExecution {
    static class ExceededTimeout {}
}

class Rejection {
    Map getUser() { return [id: 'niranjan03'] }
}

class CauseOfInterruption {
    static class UserInterruption {}
}
