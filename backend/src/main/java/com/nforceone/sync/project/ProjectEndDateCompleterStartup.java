package com.nforceone.sync.project;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Runs {@link ProjectEndDateCompleter} once when the application has finished starting (the 00:10 run may have been missed). A separate bean so hand-built ones never run at startup. */
@Component
@ConditionalOnProperty(name = ProjectEndDateCompleter.ENABLED_PROPERTY, havingValue = "true", matchIfMissing = true)
public class ProjectEndDateCompleterStartup {

    private final ProjectEndDateCompleter completer;

    public ProjectEndDateCompleterStartup(ProjectEndDateCompleter completer) {
        this.completer = completer;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        completer.run("startup");
    }
}
