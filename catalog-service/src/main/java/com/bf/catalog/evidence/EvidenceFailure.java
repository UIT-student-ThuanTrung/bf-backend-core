package com.bf.catalog.evidence;

public final class EvidenceFailure extends RuntimeException {
    public final int status;
    public final String code;
    public EvidenceFailure(int status, String code) { super(code); this.status=status; this.code=code; }
}
