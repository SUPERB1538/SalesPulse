from threading import Event
from unittest.mock import Mock, call

import pytest
from insurepulse_search.probes import SearchStatus
from insurepulse_worker import __main__ as worker


@pytest.mark.parametrize("ready, exit_code", [(True, 0), (False, 1)])
def test_once_checks_exactly_once(monkeypatch, ready, exit_code):
    check = Mock(return_value=SearchStatus(ready, True))
    monkeypatch.setattr(worker, "check_search", check)
    settings = Mock()
    assert worker.run(settings, Event(), once=True) == exit_code
    check.assert_called_once_with(settings)


def test_worker_retries_then_returns_to_normal_interval(monkeypatch):
    stop = Mock(spec=Event)
    stop.is_set.side_effect = [False, False, True]
    probe = Mock(side_effect=[SearchStatus(True, False), SearchStatus(True, True)])
    monkeypatch.setattr(worker, "check_search", probe)
    assert worker.run(Mock(), stop, once=False) == 0
    assert stop.wait.call_args_list == [call(5), call(30)]
    assert probe.call_count == 2
