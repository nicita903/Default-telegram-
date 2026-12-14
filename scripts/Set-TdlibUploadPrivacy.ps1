param([Parameter(Mandatory = $true)][string]$Source)
$ErrorActionPreference = 'Stop'

function Replace-Once([string]$Relative, [string]$Before, [string]$After) {
    $path = Join-Path $Source $Relative
    $text = [IO.File]::ReadAllText($path).Replace("`r`n", "`n")
    $Before = $Before.Replace("`r`n", "`n")
    $After = $After.Replace("`r`n", "`n")
    if ($text.Contains($After)) { return }
    if (!$text.Contains($Before)) { throw "TDLib upload privacy patch did not match $Relative" }
    [IO.File]::WriteAllText($path, $text.Replace($Before, $After))
}

Replace-Once 'td/telegram/OptionManager.cpp' @'
    if (name == "utc_time_offset") {
'@ @'
    if (name == "utc_time_offset" || name == "default_upload_activity") {
'@

Replace-Once 'td/telegram/OptionManager.cpp' @'
    case 'd':
      if (!is_bot && set_boolean_option("disable_animated_emoji")) {
'@ @'
    case 'd':
      if (!is_bot && set_string_option("default_upload_activity", [](Slice value) {
            return value.size() <= 65536 && (value[0] == '0' || value[0] == '1');
          })) {
        return;
      }
      if (!is_bot && set_boolean_option("disable_animated_emoji")) {
'@

Replace-Once 'td/telegram/MessagesManager19.cpp' @'
#include "td/telegram/MessagesManager.h"
'@ @'
#include "td/telegram/MessagesManager.h"
#include "td/telegram/OptionManager.h"
'@

Replace-Once 'td/telegram/MessagesManager19.cpp' @'
  DialogAction action = DialogAction::get_uploading_action(m->content->get_type(), progress);
'@ @'
  // DEFAULT: this timer emits indicators independently of the JSON sendChatAction API.
  // A missing policy stays private until the application restores the account settings.
  auto upload_policy = td_->option_manager_->get_option_string("default_upload_activity", "1");
  auto content_type = m->content->get_type();
  auto split = upload_policy.find(';');
  if (split != string::npos) {
    bool recording = content_type == MessageContentType::Video || content_type == MessageContentType::VideoNote ||
                     content_type == MessageContentType::VoiceNote;
    upload_policy = recording ? upload_policy.substr(split + 1) : upload_policy.substr(0, split);
  }
  auto exception = (PSLICE() << ',' << dialog_id.get() << ',').str();
  if (upload_policy.empty() || (upload_policy[0] == '1') != (upload_policy.find(exception) != string::npos)) {
    return;
  }
  DialogAction action = DialogAction::get_uploading_action(m->content->get_type(), progress);
'@
