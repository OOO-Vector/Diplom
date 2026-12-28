package com.teamai.orchestrator.memory;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import com.knuddels.jtokkit.api.IntArrayList;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

@Component
class KnowledgeTokens {
    private static final int SIZE=500;
    private static final int OVERLAP=100;
    private static final int MAX_CHUNKS=2048;
    private final Encoding encoding=Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.CL100K_BASE);

    record Chunk(String text,int tokens) {}

    int count(String text) { return encoding.countTokensOrdinary(text); }

    String retrievalQuery(String text) {
        String query=text.strip();
        while (count(query)>512) {
            int length=query.codePointCount(0,query.length());
            query=query.substring(0,query.offsetByCodePoints(0,length/2)).stripTrailing();
        }
        // A long prefix of space characters can disappear when shortening.
        return query.isBlank()?text.strip().codePoints().filter(c->!Character.isWhitespace(c) && !Character.isSpaceChar(c))
                .limit(128).collect(StringBuilder::new,StringBuilder::appendCodePoint,StringBuilder::append).toString():query;
    }

    List<Chunk> chunks(String text) {
        if (text.isBlank()) return List.of();
        IntArrayList tokens=encoding.encodeOrdinary(text);
        List<Chunk> chunks=new ArrayList<>();
        int start=0;
        while (start<tokens.size()) {
            int end=Math.min(start+SIZE,tokens.size());
            Chunk chunk=null;
            while (end>start) {
                String candidate=decode(tokens,start,end);
                if (candidate!=null && candidate.codePointCount(0,candidate.length())<=4000) {
                    int size=count(candidate);
                    if (size<=SIZE) {
                        chunk=new Chunk(candidate,size);
                        break;
                    }
                }
                end--;
            }
            if (chunk==null) throw new IllegalArgumentException("Invalid UTF-8 token boundary");
            if (!chunk.text.isBlank()) {
                if (chunks.size()==MAX_CHUNKS) throw new IllegalArgumentException("Too many chunks");
                chunks.add(chunk);
            }
            if (end==tokens.size()) break;
            int next=Math.max(start+Math.max(1,(end-start)/2),end-OVERLAP);
            // BPE tokens can split a UTF-8 code point. Advance to a valid byte boundary.
            while (next<end && decode(tokens,next,end)==null) next++;
            start=next;
        }
        return List.copyOf(chunks);
    }

    private String decode(IntArrayList tokens,int start,int end) {
        var slice=new IntArrayList();
        for (int i=start;i<end;i++) slice.add(tokens.get(i));
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(encoding.decodeBytes(slice))).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }
}
