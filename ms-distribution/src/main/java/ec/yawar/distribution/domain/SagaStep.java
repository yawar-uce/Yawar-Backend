package ec.yawar.distribution.domain;

/** A step of the saga that waits for the answer of ms-inventory. */
public enum SagaStep { RESERVE, DISPATCH, DELIVER }
