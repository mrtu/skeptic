package dev.joao.skeptic.core.model;

/** Which version of a file a line refers to in a PR diff. */
public enum Side {
    /** The merge-base of the PR. */
    BASE,
    /** The PR head. */
    HEAD
}
