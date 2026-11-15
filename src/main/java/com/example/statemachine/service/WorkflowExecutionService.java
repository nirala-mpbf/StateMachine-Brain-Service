package com.example.statemachine.service;

import com.example.statemachine.dto.api.AvailableTransition;
import com.example.statemachine.dto.api.RequestMetadata;
import com.example.statemachine.dto.api.WorkflowDetails;
import com.example.statemachine.dto.persistence.Instance;
import com.example.statemachine.dto.workflow.EventProcessingResult;
import com.example.statemachine.dto.workflow.WorkflowDefinition;
import com.example.statemachine.enums.EventOutcome;
import com.example.statemachine.exception.WorkflowFailure;
import com.example.statemachine.repository.JdbcStateMachinePersist;
import com.example.statemachine.repository.JdbcWorkflowDefinitionRepository;
import com.example.statemachine.repository.JdbcWorkflowHistoryRepository;
import com.example.statemachine.repository.JdbcWorkflowInstanceRepository;
import com.example.statemachine.statemachine.WorkflowEventProcessor;
import com.example.statemachine.util.WorkflowContextKeys;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.StateMachineContext;
import org.springframework.statemachine.config.StateMachineFactory;
import org.springframework.statemachine.persist.StateMachinePersister;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WorkflowExecutionService {
    private final JdbcWorkflowDefinitionRepository definitionsRepo;
    private final JdbcWorkflowInstanceRepository workflowInstanceRepository;
    private final StateMachineFactory<String, String> factory;
    private final StateMachinePersister<String, String, String> stateMachinePersister;
    private final JdbcStateMachinePersist jdbcStateMachinePersist;
    private final JdbcWorkflowHistoryRepository history;
    private final WorkflowEventProcessor eventProcessor;

    public WorkflowExecutionService(
            JdbcWorkflowDefinitionRepository definitionsRepo,
            JdbcWorkflowInstanceRepository workflowInstanceRepository,
            StateMachineFactory<String, String> factory,
            StateMachinePersister<String, String, String> stateMachinePersister,
            JdbcStateMachinePersist jdbcStateMachinePersist,
            JdbcWorkflowHistoryRepository history,
            WorkflowEventProcessor eventProcessor) {

        this.definitionsRepo = definitionsRepo;
        this.workflowInstanceRepository = workflowInstanceRepository;
        this.factory = factory;
        this.stateMachinePersister = stateMachinePersister;
        this.jdbcStateMachinePersist = jdbcStateMachinePersist;
        this.history = history;
        this.eventProcessor = eventProcessor;
    }

    @Transactional(rollbackFor = Exception.class)
    public WorkflowDetails createWorkflow(String referenceId, String workflowKey) throws Exception {

        String definitionId = definitionsRepo.findLatestActiveDefinitionId(workflowKey);
        WorkflowDefinition workflowDefinition = definitionsRepo.loadWorkflowDefinition(definitionId);

        StateMachine<String, String> machine = factory.getStateMachine(definitionId);
        try {

            machine.startReactively().block();
            eventProcessor.checkMachineError(machine);

            workflowInstanceRepository.create(
                    referenceId, definitionId, machine.getState().getId());
            stateMachinePersister.persist(machine, referenceId);
            return buildWorkflowDetails(
                    referenceId,
                    workflowDefinition,
                    machine.getState().getId(),
                    null,
                    pendingEvents(machine.getExtendedState().getVariables()));
        } finally {
            machine.stopReactively().block();
        }
    }

    @Transactional(readOnly = true, rollbackFor = Exception.class)
    public WorkflowDetails getWorkflowState(String referenceId) throws Exception {

        Instance workflowInstance = workflowInstanceRepository.findByReference(referenceId);
        WorkflowDefinition definition = definitionsRepo.loadWorkflowDefinition(workflowInstance.definitionId());

        StateMachineContext<String, String> context = jdbcStateMachinePersist.readContext(workflowInstance);
        return buildWorkflowDetails(
                referenceId,
                definition,
                context.getState(),
                null,
                pendingEvents(context.getExtendedState().getVariables()));
    }

    @Transactional(rollbackFor = Exception.class)
    public WorkflowDetails submitEvent(RequestMetadata metadata) throws Exception {

        Instance workflowInstance = workflowInstanceRepository.lockByReference(metadata.referenceId());
        WorkflowDefinition definition = definitionsRepo.loadWorkflowDefinition(workflowInstance.definitionId());

        StateMachine<String, String> machine = factory.getStateMachine(workflowInstance.definitionId());

        try {
            stateMachinePersister.restore(machine, metadata.referenceId());
            eventProcessor.checkMachineError(machine);

            String event = metadata.event();

            if (definition.transitions().stream()
                    .noneMatch(transition -> transition.event().equals(event))) {
                throw WorkflowFailure.invalid("Unknown event for this workflow definition: " + event);
            }

            EventOutcome outcome;
            if (isDeferred(definition, machine.getState().getId(), event)) {
                // Keep this event pending until the workflow can handle it.
                LinkedHashSet<String> pending = new LinkedHashSet<>(
                        pendingEvents(machine.getExtendedState().getVariables()));
                pending.add(event);

                storePendingEvents(machine, pending);
                outcome = EventOutcome.DEFERRED;

            } else {
                // Apply the event and save its transition history.
                processAndRecordEvent(machine, event, definition.id(), metadata);
                outcome = EventOutcome.APPLIED;
                // Process pending events that can run in the new state.
                processDeferredEvents(machine, definition, metadata);
            }

            if (definition.getState(machine.getState().getId()).terminal()) {
                // Clear pending events when the workflow is complete.
                storePendingEvents(machine, Set.of());
            }

            stateMachinePersister.persist(machine, metadata.referenceId());

            return buildWorkflowDetails(
                    metadata.referenceId(),
                    definition,
                    machine.getState().getId(),
                    outcome,
                    pendingEvents(machine.getExtendedState().getVariables()));
        } finally {
            machine.stopReactively().block();
        }
    }

    private void processAndRecordEvent(
            StateMachine<String, String> machine, String event, String definitionId, RequestMetadata metadata) {

        EventProcessingResult result = eventProcessor.processEvent(machine, event);

        switch (result.outcome()) {
            case EVENT_NOT_ALLOWED ->
                throw WorkflowFailure.conflict(
                        "EVENT_NOT_ALLOWED",
                        event + " is not allowed while the workflow is " + result.currentState() + ".");

            case GUARD_REJECTED ->
                throw WorkflowFailure.conflict("GUARD_REJECTED", "A workflow guard rejected " + event + ".");

            case APPLIED ->
                history.recordTransition(
                        metadata.referenceId(),
                        definitionId,
                        result.previousState(),
                        result.event(),
                        result.currentState(),
                        metadata.requestId(),
                        metadata.idempotencyKey());
        }
    }

    private void processDeferredEvents(
            StateMachine<String, String> machine, WorkflowDefinition definition, RequestMetadata metadata) {

        LinkedHashSet<String> waiting =
                new LinkedHashSet<>(pendingEvents(machine.getExtendedState().getVariables()));
        boolean progressed;

        do {
            progressed = false;
            for (String event : List.copyOf(waiting)) {
                String currentState = machine.getState().getId();
                if (definition.getState(currentState).terminal()) {
                    waiting.clear();
                    break;
                }
                boolean configured = definition.transitions().stream()
                        .anyMatch(transition -> transition.source().equals(currentState)
                                && transition.event().equals(event));
                if (!isDeferred(definition, currentState, event) && configured) {
                    processAndRecordEvent(machine, event, definition.id(), metadata);
                    waiting.remove(event);
                    progressed = true;
                    break;
                }
            }
        } while (progressed && !waiting.isEmpty());
        storePendingEvents(machine, waiting);
    }

    private boolean isDeferred(WorkflowDefinition definition, String state, String event) {
        return definition.deferredEvents().stream()
                .anyMatch(deferred ->
                        deferred.state().equals(state) && deferred.event().equals(event));
    }

    private List<String> pendingEvents(Map<Object, Object> variables) {
        Object value = variables.get(WorkflowContextKeys.PENDING_EVENTS);
        return value instanceof Collection<?> events
                ? events.stream().map(String.class::cast).toList()
                : List.of();
    }

    private void storePendingEvents(StateMachine<String, String> machine, Collection<String> events) {
        if (events.isEmpty()) {
            machine.getExtendedState().getVariables().remove(WorkflowContextKeys.PENDING_EVENTS);
        } else {
            machine.getExtendedState().getVariables().put(WorkflowContextKeys.PENDING_EVENTS, new ArrayList<>(events));
        }
    }

    private WorkflowDetails buildWorkflowDetails(
            String referenceId,
            WorkflowDefinition definition,
            String state,
            EventOutcome outcome,
            List<String> pendingEvents) {

        List<AvailableTransition> available = definition.transitions().stream()
                .filter(transition -> transition.source().equals(state))
                .map(transition -> new AvailableTransition(transition.event(), transition.target()))
                .toList();

        AvailableTransition next = available.size() == 1 ? available.getFirst() : null;

        return new WorkflowDetails(
                referenceId,
                definition.workflowKey(),
                definition.version(),
                state,
                next == null ? null : next.event(),
                next == null ? null : next.nextState(),
                definition.getState(state).terminal(),
                available,
                outcome,
                pendingEvents);
    }
}
