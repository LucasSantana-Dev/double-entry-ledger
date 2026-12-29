alter table transfers
    add column reversal_of_id uuid references transfers (id),
    add constraint transfer_reversed_once unique (reversal_of_id),
    add constraint transfer_cannot_reverse_itself check (reversal_of_id <> id);
