package com.cp.agent.extract;

@FunctionalInterface
public interface SlotExtractor {
    RiskSlots extract(String userInput);
}
