insert into storage.buckets (id, name, public, file_size_limit)
values ('notes-reader', 'notes-reader', false, 50331648)
on conflict (id) do update set public = false, file_size_limit = excluded.file_size_limit;

drop policy if exists "Notes Reader list and download own notes" on storage.objects;
create policy "Notes Reader list and download own notes"
on storage.objects for select to authenticated
using (bucket_id = 'notes-reader' and (storage.foldername(name))[1] = (select auth.uid()::text));

drop policy if exists "Notes Reader upload own notes" on storage.objects;
create policy "Notes Reader upload own notes"
on storage.objects for insert to authenticated
with check (bucket_id = 'notes-reader' and (storage.foldername(name))[1] = (select auth.uid()::text));

drop policy if exists "Notes Reader replace own notes" on storage.objects;
create policy "Notes Reader replace own notes"
on storage.objects for update to authenticated
using (bucket_id = 'notes-reader' and (storage.foldername(name))[1] = (select auth.uid()::text))
with check (bucket_id = 'notes-reader' and (storage.foldername(name))[1] = (select auth.uid()::text));
