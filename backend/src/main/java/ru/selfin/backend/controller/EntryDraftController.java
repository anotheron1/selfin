
package ru.selfin.backend.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import ru.selfin.backend.dto.EntryDraftRequest;
import ru.selfin.backend.service.EntryDraftService;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping(path = "/api/v1/entry-drafts", produces = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
public class EntryDraftController {
    private final EntryDraftService drafts;

    @GetMapping("/context")
    public String context(@RequestParam(required = false) @Pattern(regexp = "categories|funds|cards") String section,
                          @RequestParam(defaultValue = "0") @Min(0) int offset,
                          @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        return drafts.context(section, offset, limit).toString();
    }

    @PostMapping
    @WritesData(false)
    public String prepare(@RequestHeader("Idempotency-Key") UUID attempt, @Valid @RequestBody EntryDraftRequest input,
                          @RequestParam(defaultValue = "false") boolean singleFact) {
        return drafts.prepare(input, attempt, singleFact).toString();
    }

    @GetMapping("/{id}")
    public String get(@PathVariable UUID id, @RequestParam(defaultValue = "0") @Min(0) int offset,
                      @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        return drafts.get(id, offset, limit).toString();
    }

    @GetMapping("/by-ref/{ref}")
    public String byRef(@PathVariable UUID ref, @RequestParam(defaultValue = "0") @Min(0) int offset,
                        @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        return drafts.getByRef(ref, offset, limit).toString();
    }

    @PostMapping("/{id}/decline")
    @WritesData(false)
    public String decline(@PathVariable UUID id) {
        return drafts.decline(id).toString();
    }

    @PostMapping("/{id}/commit")
    @WritesData(onlyCreated = true)
    public ResponseEntity<String> commit(@PathVariable UUID id) {
        return response(drafts.commit(id));
    }

    @PostMapping("/{id}/undo-preview")
    @WritesData(false)
    public String undoPreview(@PathVariable UUID id, @RequestParam(required = false) UUID ref) {
        return drafts.undo(id, ref, null).body().toString();
    }

    @PostMapping("/{id}/undo")
    @WritesData(onlyCreated = true)
    public ResponseEntity<String> undo(@PathVariable UUID id, @Valid @RequestBody EntryDraftRequest.Undo input) {
        return response(drafts.undo(id, input.ref(), input.previewToken()));
    }

    @ExceptionHandler(EntryDraftService.Outcome.class)
    public ResponseEntity<Map<String, Object>> outcome(EntryDraftService.Outcome e) {
        return ResponseEntity.status(e.http()).body(e.body());
    }

    private static ResponseEntity<String> response(EntryDraftService.Result result) {
        return ResponseEntity.status(result.written() ? 201 : 200).body(result.body().toString());
    }
}
