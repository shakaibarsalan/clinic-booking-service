package dev.shakaib.booking;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
class Errors extends ResponseEntityExceptionHandler {

    @ExceptionHandler
    ResponseEntity<ProblemDetail> booking(BookingException e) {
        return ResponseEntity.status(e.status).body(problem(e));
    }

    /** Names the fields that are wrong, for the agent to ask again. Never repeats what was sent. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException e, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, "some fields are missing or wrong");
        problem.setProperty("fields", e.getFieldErrors().stream().map(error -> error.getField()).distinct().sorted().toList());
        return ResponseEntity.unprocessableContent().body(problem);
    }

    static ProblemDetail problem(BookingException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(e.status, e.getMessage());
        problem.setProperty("say", e.say);
        return problem;
    }
}
