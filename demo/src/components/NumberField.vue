<script setup lang="ts">
import { ref } from 'vue';

/**
 * `UInputNumber` that never hands out "no value".
 *
 * Emptying the field makes it emit `undefined`. Everything typed here ends in the saved config and
 * then in an engine DTO, where a missing number is either a silent default or a NaN. An emptied
 * field therefore keeps its last value and shows it again.
 */
defineOptions({ inheritAttrs: false });

defineProps<{ modelValue: number }>();

const emit = defineEmits<{ 'update:modelValue': [value: number] }>();

// The model did not change, so nothing would repaint the emptied input: remount it.
const generation = ref(0);

const onUpdate = (value: number | null | undefined) => {
    if (typeof value === 'number' && Number.isFinite(value)) {
        emit('update:modelValue', value);
    } else {
        generation.value++;
    }
};
</script>

<template>
    <UInputNumber
        :key="generation"
        v-bind="$attrs"
        :modelValue="modelValue"
        @update:modelValue="onUpdate"
    />
</template>
