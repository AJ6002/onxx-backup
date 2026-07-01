package com.iconnex.edge.application;

import com.iconnex.edge.configuration.IoMap;
import com.iconnex.edge.domain.ModelDescriptor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
@Slf4j
public class TagMappingEngine {

    public Map<String, Float> mapInputs(ModelDescriptor descriptor, Map<String, ?> rawTags) {
        Map<String, Float> mapped = new HashMap<>();
        List<String> missing = new ArrayList<>();

        for (IoMap.InputMapping mapping : descriptor.getInputs()) {
            String sourceTag = mapping.getSource();
            String feature = mapping.getFeature();

            Object rawVal = rawTags.get(sourceTag);
            if (rawVal == null) {
                missing.add(sourceTag);
                continue;
            }

            float floatVal;
            if (rawVal instanceof Number) {
                floatVal = ((Number) rawVal).floatValue();
            } else {
                String strVal = rawVal.toString().trim();
                if ("true".equalsIgnoreCase(strVal)) {
                    floatVal = 1.0f;
                } else if ("false".equalsIgnoreCase(strVal)) {
                    floatVal = 0.0f;
                } else {
                    try {
                        floatVal = Float.parseFloat(strVal);
                    } catch (NumberFormatException e) {
                        log.error("Failed to parse tag '{}' value '{}' as float", sourceTag, strVal);
                        throw new IllegalArgumentException("Tag value is not a valid float: " + sourceTag + " = " + strVal);
                    }
                }
            }
            mapped.put(feature, floatVal);
        }

        if (!missing.isEmpty()) {
            log.error("Required mapping tags missing from inputs: {}", missing);
            throw new com.iconnex.edge.api.exception.MissingTagsException(missing);
        }

        return mapped;
    }

    public List<String> getOrderedFeatures(ModelDescriptor descriptor) {
        List<String> ordered = new ArrayList<>();
        for (IoMap.InputMapping mapping : descriptor.getInputs()) {
            ordered.add(mapping.getFeature());
        }
        return ordered;
    }
}
