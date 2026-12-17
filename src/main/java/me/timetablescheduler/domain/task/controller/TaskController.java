package me.timetablescheduler.domain.task.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.List;
import lombok.RequiredArgsConstructor;
import me.timetablescheduler.auth.security.CustomUserDetails;
import me.timetablescheduler.domain.task.dto.TaskRequest;
import me.timetablescheduler.domain.task.dto.TaskResponse;
import me.timetablescheduler.domain.task.service.TaskService;
import me.timetablescheduler.domain.task.service.TaskRescheduleService;
import me.timetablescheduler.domain.task.service.TaskRescheduleTargetService;
import me.timetablescheduler.domain.task.service.TaskCancellationService;
import me.timetablescheduler.domain.task.type.RescheduleScope;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/tasks")
public class TaskController {
	private final TaskCancellationService taskCancellationService;
	private final TaskRescheduleService taskRescheduleService;
	private final TaskRescheduleTargetService taskRescheduleTargetService;

	public record RescheduleRequest(@NotNull LocalDateTime startAt, UUID expectedRevision, RescheduleScope scope) {}

	@PostMapping("/reschedule/targets")
	public TaskRescheduleTargetService.Result rescheduleTargets(
		@Valid @RequestBody TaskRescheduleTargetService.Request request,
		@AuthenticationPrincipal CustomUserDetails userDetails
	) {
		return taskRescheduleTargetService.find(userDetails.getId(), request);
	}

	@GetMapping("/{taskId}/reschedule/options")
	public TaskRescheduleService.Options rescheduleOptions(@PathVariable Long taskId, @RequestParam RescheduleScope scope,
		@AuthenticationPrincipal CustomUserDetails userDetails) {
		return taskRescheduleService.options(userDetails.getId(), taskId, scope);
	}

	@PostMapping("/{taskId}/reschedule")
	public TaskRescheduleService.Result reschedule(@PathVariable Long taskId, @Valid @RequestBody RescheduleRequest request,
		@AuthenticationPrincipal CustomUserDetails userDetails) {
		return taskRescheduleService.start(userDetails.getId(), taskId, request.startAt(), request.expectedRevision(), request.scope());
	}

	@PostMapping("/{taskId}/reschedule/{revision}/check")
	public TaskRescheduleService.Result checkReschedule(@PathVariable Long taskId, @PathVariable UUID revision,
		@AuthenticationPrincipal CustomUserDetails userDetails) {
		return taskRescheduleService.resolve(userDetails.getId(), taskId, revision, TaskRescheduleService.RecoveryAction.CHECK);
	}

	@PostMapping("/{taskId}/reschedule/{revision}/retry")
	public TaskRescheduleService.Result retryReschedule(@PathVariable Long taskId, @PathVariable UUID revision,
		@AuthenticationPrincipal CustomUserDetails userDetails) {
		return taskRescheduleService.resolve(userDetails.getId(), taskId, revision, TaskRescheduleService.RecoveryAction.RETRY);
	}

	@PostMapping("/{taskId}/reschedule/{revision}/keep")
	public TaskRescheduleService.Result keepReschedule(@PathVariable Long taskId, @PathVariable UUID revision,
		@AuthenticationPrincipal CustomUserDetails userDetails) {
		return taskRescheduleService.resolve(userDetails.getId(), taskId, revision, TaskRescheduleService.RecoveryAction.KEEP);
	}

	@PostMapping("/{taskId}/cancel")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void cancel(@PathVariable Long taskId, @AuthenticationPrincipal CustomUserDetails userDetails) {
		taskCancellationService.cancel(taskId, userDetails.getId());
	}
	private final TaskService taskService;

	@GetMapping
	public List<TaskResponse.Read> readAll(@AuthenticationPrincipal CustomUserDetails userDetails) {
		return taskService.readAll(userDetails.getId());
	}

	@GetMapping("/{taskId}")
	public TaskResponse.Read read(
		@PathVariable Long taskId,
		@AuthenticationPrincipal CustomUserDetails userDetails
	) {
		return taskService.read(taskId, userDetails.getId());
	}

	// LLM 호출해서 자연어 받고, 자연어 처리 후 저장
	@PostMapping("/natural-language")
	@ResponseStatus(HttpStatus.CREATED)
	public TaskResponse.Create createFromNaturalLanguage(
		@AuthenticationPrincipal CustomUserDetails userDetails,
		@Valid @RequestBody TaskRequest.NaturalLanguage naturalLanguage
	) {
		return taskService.createFromNaturalLanguage(userDetails.getId(), naturalLanguage);
	}

	@PostMapping("/natural-language/submit")
	public ResponseEntity<TaskResponse.NaturalLanguageSubmit> submitNaturalLanguage(
		@AuthenticationPrincipal CustomUserDetails userDetails,
		@Valid @RequestBody TaskRequest.NaturalLanguageSubmit naturalLanguage
	) {
		TaskResponse.NaturalLanguageSubmit result = taskService.submitNaturalLanguage(userDetails.getId(), naturalLanguage);
		HttpStatus status = result instanceof TaskResponse.NaturalLanguageSubmit.Created ? HttpStatus.CREATED : HttpStatus.OK;
		return ResponseEntity.status(status).body(result);
	}

	@PutMapping("/{taskId}")
	public TaskResponse.Read update(
		@PathVariable Long taskId,
		@Valid @RequestBody TaskRequest.Update request,
		@AuthenticationPrincipal CustomUserDetails userDetails
	) {
		return taskService.update(taskId, request, userDetails.getId());
	}

	@DeleteMapping("/{taskId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void delete(
		@PathVariable Long taskId,
		@AuthenticationPrincipal CustomUserDetails userDetails
	) {
		taskService.delete(taskId, userDetails.getId());
	}
}
