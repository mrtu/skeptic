package dev.joao.skeptic.app.api.annotations;

import dev.joao.skeptic.app.api.jobs.ApiProblems;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** {@link ApiProblems} for the annotation page: every error an RFC 9457 problem, anything unexpected a bare 500. */
@RestControllerAdvice(basePackageClasses = AnnotationProblems.class)
public class AnnotationProblems extends ApiProblems {}
