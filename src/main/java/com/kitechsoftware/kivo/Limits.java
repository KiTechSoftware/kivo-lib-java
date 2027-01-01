package com.kitechsoftware.kivo;

public record Limits(int sourceBytes, int nesting, int tokens, int visits, int expansionBytes,
                     int numericDigits, int decimalExponent, int commentDepth, int importedDocuments,
                     int importDepth, int aggregateBytes, int aggregateTokens, int patternLength,
                     int patternRepetition, int patternWork, int schemaApplications) {
    public Limits() { this(1 << 20, 128, 100000, 100000, 8 << 20, 4096, 10000, 64,
        256, 32, 8 << 20, 800000, 4096, 1000, 1000000, 100000); }
    public Limits {
        int[] values = {sourceBytes,nesting,tokens,visits,expansionBytes,numericDigits,decimalExponent,
            commentDepth,importedDocuments,importDepth,aggregateBytes,aggregateTokens,patternLength,
            patternRepetition,patternWork,schemaApplications};
        int[] max = {16 << 20,128,1000000,1000000,64 << 20,4096,10000,256,1024,64,128 << 20,
            8000000,16384,1000,100000000,1000000};
        for (int i=0;i<values.length;i++) if(values[i]<1 || values[i]>max[i])
            throw new IllegalArgumentException("Invalid resource limits");
    }
}
