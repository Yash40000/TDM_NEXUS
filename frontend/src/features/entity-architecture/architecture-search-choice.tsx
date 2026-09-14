'use client';

import { useMemo, useState } from 'react';
import { Badge, Button, Group, Modal, Stack, Text, TextInput } from '@mantine/core';
import { IconCheck, IconSearch } from '@tabler/icons-react';

export type ArchitectureSearchChoiceOption = {
  value: string;
  label: string;
  description?: string;
  keywords?: string;
};

type Props = {
  label: string;
  description?: string;
  value: string | null;
  options: ArchitectureSearchChoiceOption[];
  onChange: (value: string | null) => void;
  placeholder?: string;
  modalTitle?: string;
  searchPlaceholder?: string;
  emptyMessage?: string;
  disabled?: boolean;
  clearable?: boolean;
  className?: string;
  hideLabel?: boolean;
};

export function ArchitectureSearchChoice({
  label,
  description,
  value,
  options,
  onChange,
  placeholder = `Choose ${label.toLowerCase()}`,
  modalTitle = `Choose ${label.toLowerCase()}`,
  searchPlaceholder = `Search ${label.toLowerCase()}`,
  emptyMessage = 'No matching choices.',
  disabled,
  clearable,
  className,
  hideLabel
}: Props) {
  const [opened, setOpened] = useState(false);
  const [search, setSearch] = useState('');
  const selected = options.find((option) => option.value === value);
  const filtered = useMemo(() => {
    const needle = normalize(search);
    if (!needle) return options;
    return options.filter((option) => normalize(`${option.label} ${option.description || ''} ${option.keywords || ''} ${option.value}`).includes(needle));
  }, [options, search]);

  function open() {
    if (disabled) return;
    setSearch('');
    setOpened(true);
  }

  return (
    <div className={['architecture-search-choice', className].filter(Boolean).join(' ')}>
      {!hideLabel ? <>
        <Text component="span" className="architecture-search-choice-label">{label}</Text>
        {description ? <Text component="span" className="architecture-search-choice-description">{description}</Text> : null}
      </> : null}
      <Button
        type="button"
        variant="default"
        fullWidth
        disabled={disabled}
        rightSection={<IconSearch size={15} />}
        className="architecture-search-choice-trigger"
        aria-label={`${label}: ${selected?.label || placeholder}`}
        title={selected?.label || placeholder}
        onClick={open}
      >
        <span className={selected ? 'architecture-search-choice-value' : 'architecture-search-choice-value is-placeholder'}>
          {selected?.label || placeholder}
        </span>
      </Button>

      <Modal
        opened={opened}
        onClose={() => setOpened(false)}
        title={modalTitle}
        closeButtonProps={{ 'aria-label': `Close ${modalTitle}` }}
        size="lg"
        centered
      >
        <Stack gap="md">
          <TextInput
            leftSection={<IconSearch size={16} />}
            placeholder={searchPlaceholder}
            aria-label={searchPlaceholder}
            value={search}
            onChange={(event) => setSearch(event.currentTarget.value)}
            spellCheck={false}
            autoFocus
          />
          <div className="entity-architecture-browser-list" role="listbox" aria-label={label}>
            {filtered.map((option) => {
              const isSelected = option.value === value;
              return (
                <button
                  key={option.value}
                  type="button"
                  role="option"
                  aria-selected={isSelected}
                  aria-label={`Choose ${option.label}`}
                  className="entity-architecture-browser-row"
                  onClick={() => {
                    onChange(option.value);
                    setOpened(false);
                  }}
                >
                  <span className="entity-architecture-browser-icon">{isSelected ? <IconCheck size={17} /> : <IconSearch size={17} />}</span>
                  <span className="entity-architecture-browser-copy">
                    <b>{option.label}</b>
                    {option.description ? <small>{option.description}</small> : null}
                  </span>
                  {isSelected ? <Badge variant="light">Selected</Badge> : null}
                </button>
              );
            })}
            {!filtered.length ? <Text c="dimmed" size="sm" ta="center" py="xl">{emptyMessage}</Text> : null}
          </div>
          {clearable && value ? (
            <Group justify="flex-end">
              <Button variant="subtle" color="gray" onClick={() => { onChange(null); setOpened(false); }}>Clear selection</Button>
            </Group>
          ) : null}
        </Stack>
      </Modal>
    </div>
  );
}

function normalize(value: string) {
  return value.trim().toLowerCase();
}
